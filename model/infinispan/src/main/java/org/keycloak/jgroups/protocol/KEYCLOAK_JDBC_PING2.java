/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.jgroups.protocol;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.keycloak.common.util.Time;
import org.keycloak.connections.jpa.JpaConnectionProviderFactory;

import org.jgroups.Address;
import org.jgroups.BytesMessage;
import org.jgroups.Event;
import org.jgroups.Message;
import org.jgroups.PhysicalAddress;
import org.jgroups.View;
import org.jgroups.annotations.Property;
import org.jgroups.conf.AttributeType;
import org.jgroups.conf.ClassConfigurator;
import org.jgroups.logging.Log;
import org.jgroups.protocols.JDBC_PING2;
import org.jgroups.protocols.MERGE3;
import org.jgroups.protocols.PingData;
import org.jgroups.protocols.PingHeader;
import org.jgroups.protocols.VERIFY_SUSPECT2;
import org.jgroups.protocols.pbcast.GMS;
import org.jgroups.protocols.pbcast.ViewHandler;
import org.jgroups.protocols.relay.SiteUUID;
import org.jgroups.stack.IpAddress;
import org.jgroups.util.MessageBatch;
import org.jgroups.util.NameCache;
import org.jgroups.util.UUID;
import org.jgroups.util.Util;

import static java.sql.ResultSet.CONCUR_UPDATABLE;
import static java.sql.ResultSet.TYPE_FORWARD_ONLY;

/**
 * {@link JDBC_PING2} for Keycloak, using Keycloak's database connections, with a cluster health check and a self-quarantine
 * for a coordinator that cannot reach the discovery database.
 * <p>
 * Peers only elect a new coordinator when the JGroups view changes, which does not happen while the coordinator is alive
 * but cannot publish discovery metadata. If the coordinator could not publish it for half of the {@link #staleness_timeout}
 * since its last successful publication, it:
 * <ol>
 *     <li>announces a view without itself, so the other members agree on a new coordinator right away
 *     (see {@link #handOverCoordination}),</li>
 *     <li>blocks all membership messages (GMS, MERGE3 and discovery) in both directions, so that it is not merged back
 *     while the database is unavailable; after a short grace period, it also drops all messages to nodes that are not
 *     in its view, as any message keeps a peer that missed the hand-over view from removing this node by failure detection,</li>
 *     <li>suspects its peers locally to become a singleton at once (see {@link #suspectPeers}).</li>
 * </ol>
 * It lifts the block once its view is a singleton, database reads and writes succeed, and the local caches have been cleared
 * through {@link #setOnHealthRestored}. It then rejoins by the regular merge. If a peer misses the announced view,
 * the heartbeat-based failure detection removes the node.
 */
public class KEYCLOAK_JDBC_PING2 extends JDBC_PING2 {

    private static final int HEALTH_CHECK_INTERVAL_SECONDS = 10;
    private static final long HANDOVER_TIMEOUT_MILLIS = 2000;
    private static final int HEALTH_CHECK_REPEAT_LOG_CYCLES = 180; // re-log after 180 * 10s = 30 minutes

    @Property(description = "SQL to count entries in the JDBC_PING table belonging to cluster names other than the current one. "
            + "Used to detect multiple clusters sharing the same database without the stateless feature.")
    protected String select_other_clusters_count_sql =
            "SELECT COUNT(*) FROM jgroups WHERE cluster != ? AND last_update >= ?";

    @Property(description = "Whether multiple cluster names in the JDBC_PING table are permitted. "
            + "Set to true when the stateless feature is enabled, as it provides the cross-cluster cache invalidation "
            + "mechanism that makes multi-cluster setups safe.")
    protected boolean allow_multiple_clusters = false;

    private static final Executor NETWORK_TIMEOUT_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "jdbc-ping-network-timeout");
        t.setDaemon(true);
        return t;
    });

    private JpaConnectionProviderFactory factory;
    private volatile HealthStatus previousHealthStatus = HealthStatus.HEALTHY;
    // address of a member that left the view -> time in seconds when it left
    private final Map<Address, Long> leftMembers = new ConcurrentHashMap<>();
    private volatile int cyclesSinceLastLog = 0;
    private volatile Future<?> healthCheckTask;
    private volatile Runnable onHealthRestored;

    /**
     * Epoch milliseconds of the first failed publication by this node as a coordinator, of its own row or of the row of another member,
     * or zero when no failure is outstanding. It is reset by a successful publication of the coordinator row only.
     * Successful reads do not reset it, since they do not prove that discovery metadata can be refreshed.
     */
    private volatile long coordinatorWriteFailureSince;
    /**
     * Epoch milliseconds of the last successful publication of this node's coordinator row; while a failure is outstanding, it is
     * the point from which the {@link #getQuarantineDelay() quarantine delay} is measured.
     * The row expires {@link #staleness_timeout} after this point, and peers then report not ready as they find no coordinator.
     * Quarantining after a fraction of that time hands over coordination before the row expires, while retrying
     * the publication in the meantime (see {@link #startInfoWriter}) avoids turning a transient write failure into a partition.
     */
    private volatile long lastCoordinatorWriteSuccess;
    /**
     * Membership messages are blocked in both directions, see {@link #isMembershipMessage}.
     */
    private volatile boolean quarantined;
    private volatile long quarantinedAtNanos;
    /**
     * Time after the start of the quarantine during which this node still replies to nodes that are not in its view.
     * Peers that missed the hand-over view then still get their requests answered, which gives Infinispan time to rebalance,
     * and their failure detection removes this node after the replies stop. The grace period delays that removal,
     * so such a peer can report not ready for a short time after this node's discovery row expires.
     */
    protected long former_peer_grace_millis = 20000L;
    /**
     * Membership messages are only blocked when received. Set while handing over coordination, to prevent a merge with the peers
     * while the view without this node is being sent.
     */
    private volatile boolean receiveBlocked;
    /**
     * Counted down once the view announced by {@link #handOverCoordination} has been passed to the transport; null otherwise.
     */
    private volatile CountDownLatch viewSent;
    /**
     * Set atomically with the decision to hand over coordination, and until the node is quarantined.
     * It restricts publications like a quarantine does, as publications from the old view could otherwise overwrite
     * the discovery rows of the successor, while the hand-over view itself is still sent.
     */
    private volatile boolean handingOver;

    @Property(description="Staleness timeout in milliseconds. The coordinator will update the entries once 25%-30% of the time has passed.", type= AttributeType.TIME)
    protected long staleness_timeout = 60000L;

    public boolean isQuarantined() {
        return quarantined;
    }

    protected void setQuarantined(boolean quarantined) {
        if (quarantined && !this.quarantined) {
            quarantinedAtNanos = System.nanoTime();
        }
        this.quarantined = quarantined;
    }

    /**
     * Whether a message is part of the membership protocols: GMS (views, joins, merges), MERGE3, discovery and the verification of suspected members.
     * Only these are blocked while quarantined: a singleton view never sends other messages to its former peers,
     * but membership messages could bring it back into their view before the database works again.
     * All other messages keep flowing, so local operations don't stall on dropped messages.
     */
    private boolean isMembershipMessage(Message message) {
        return message.getHeader(id) != null
                || message.getHeader(ClassConfigurator.getProtocolId(GMS.class)) != null
                || message.getHeader(ClassConfigurator.getProtocolId(MERGE3.class)) != null
                // answering a peer's verification of its suspicion would cancel it, and the peer would keep this node in its view
                || message.getHeader(ClassConfigurator.getProtocolId(VERIFY_SUSPECT2.class)) != null;
    }

    private boolean isFormerPeer(Address dest) {
        View current = view;
        return dest != null && !Objects.equals(local_addr, dest) && (current == null || !current.containsMember(dest));
    }

    private boolean isBlocked(Message message) {
        return (quarantined || receiveBlocked) && !Objects.equals(local_addr, message.getSrc()) && isMembershipMessage(message);
    }

    @Override
    public Object up(Message message) {
        return isBlocked(message) ? null : super.up(message);
    }

    @Override
    public void up(MessageBatch batch) {
        if (quarantined || receiveBlocked) {
            batch.removeIf(this::isBlocked, true);
        }
        if (!batch.isEmpty()) {
            super.up(batch);
        }
    }

    @Override
    public Object down(Message message) {
        if (quarantined && isFormerPeer(message.getDest())
                && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - quarantinedAtNanos) >= former_peer_grace_millis) {
            // Any message, including an acknowledgement, would count as a heartbeat for the failure detection of a peer
            // that missed the hand-over view, and it would keep this node in its view.
            log.trace("%s: dropping message to %s while isolated", local_addr, message.getDest());
            return null;
        }
        if (!quarantined || Objects.equals(local_addr, message.getDest()) || !isMembershipMessage(message)) {
            Object result = super.down(message);
            CountDownLatch sent = viewSent;
            if (sent != null && message.getHeader(ClassConfigurator.getProtocolId(GMS.class)) instanceof GMS.GmsHeader header
                    && header.getType() == GMS.GmsHeader.VIEW) {
                sent.countDown();
            }
            return result;
        }
        if (message.getDest() == null && !message.isFlagSet(Message.TransientFlag.DONT_LOOPBACK)) {
            if (message.getSrc() == null) {
                message.setSrc(local_addr);
            }
            // Preserve local protocol progress without sending the multicast to remote peers.
            return super.up(message);
        }
        return null;
    }

    // Discovery's response methods otherwise bypass down(Message), including delayed responses.
    @Override
    protected void sendDiscoveryResponse(Address address, PhysicalAddress physicalAddress, String name,
            Address destination, boolean coordinator) {
        PingData data = new PingData(address, is_server, name, physicalAddress).coord(coordinator);
        sendDiscoveryMessage(new BytesMessage(destination)
                .setFlag(Message.Flag.OOB, Message.Flag.DONT_BUNDLE)
                .putHeader(id, new PingHeader(PingHeader.GET_MBRS_RSP))
                .setArray(marshal(data)));
    }

    @Override
    protected void sendDiscoveryResponse(List<PingData> members, Address destination) {
        sendDiscoveryMessage(new BytesMessage(destination)
                .setFlag(Message.Flag.OOB, Message.Flag.DONT_BUNDLE)
                .setFlag(Message.TransientFlag.DONT_BLOCK)
                .putHeader(id, new PingHeader(PingHeader.GET_MBRS_RSP))
                .setArray(marshal(members)));
    }

    private void sendDiscoveryMessage(Message message) {
        if (quarantined) {
            return;
        }
        if (stagger_timeout > 0) {
            int viewSize = view != null ? view.size() : 10;
            int rank = Util.getRank(view, local_addr);
            long delay = rank == 0 ? Util.random(stagger_timeout)
                    : stagger_timeout * rank / viewSize - stagger_timeout / viewSize;
            // Quarantine may start after this response is queued, so recheck it through down(Message) when sending.
            timer.schedule(() -> down(message), delay, TimeUnit.MILLISECONDS, sends_can_block);
        } else {
            down(message);
        }
    }

    @Override
    protected void loadDriver() {
        //no-op, using JpaConnectionProviderFactory
    }

    @Override
    protected Connection getConnection() throws SQLException {
        Connection connection = null;
        try {
            connection = factory.getConnection();
            try {
                connection.setNetworkTimeout(NETWORK_TIMEOUT_EXECUTOR, (int) (staleness_timeout / 6));
            } catch (SQLFeatureNotSupportedException e) {
                log.warn("JDBC driver does not support setNetworkTimeout. " +
                        "Health check queries may hang during database outages.");
            }
            return connection;
        } catch (Exception e) {
            if (connection != null) {
                try { connection.close(); } catch (SQLException ignored) {}
            }
            var cause = e.getCause();
            if (cause instanceof SQLException sql) {
                // it should hit this branch 100% of the time
                throw sql;
            }
            //... but to be future proof ...
            throw new SQLException(e);
        }
    }

    @Override
    public void init() throws Exception {
        if (!write_data_on_find) {
            throw new RuntimeException("Running this without write_data_on_find is not safe");
        }
        if (!remove_all_data_on_view_change) {
            throw new RuntimeException("Running this without remove_all_data_on_view_change is not safe");
        }
        super.init();
    }

    protected void insert(Connection connection, PingData data, String clustername) throws SQLException {
        lock.lock();
        try(PreparedStatement ps=connection.prepareStatement(insert_single_sql)) {
            Address address=data.getAddress();
            String addr= Util.addressToString(address);
            String name=address instanceof SiteUUID ? ((SiteUUID)address).getName() : NameCache.get(address);
            PhysicalAddress ip_addr=data.getPhysicalAddr();
            String ip=ip_addr.toString();
            ps.setString(1, addr);
            ps.setString(2, name);
            ps.setString(3, clustername);
            ps.setString(4, ip);
            ps.setBoolean(5, data.isCoord());
            ps.setLong(6, Time.currentTime());
            ps.setString(7, view != null && view.getCoord() != null ? Util.addressToString(view.getCoord()) : null);
            if (log.isTraceEnabled())
                log.trace("%s: SQL for insertion: %s", local_addr, ps);
            ps.executeUpdate();
            log.debug("%s: inserted %s for cluster %s", local_addr, address, clustername);
        } finally {
            lock.unlock();
        }
    }

    @Override
    protected void handleView(View new_view, View old_view, boolean coord_changed) {
        super.handleView(new_view, old_view, coord_changed);
        trackLeftMembers(new_view, old_view);
        if (coord_changed) {
            try {
                removeStaleEntries();
            } catch (Exception e) {
                log.error(String.format("%s: failed handling view change", local_addr), e);
            }
        }
    }

    /**
     * Remember when members left the view. Their row is allocated to themselves and stays in the table until it is stale,
     * and could win the split-brain decision against this node.
     * As only a member itself writes its coordinator row, a row updated after the member left shows that it is alive again.
     */
    private void trackLeftMembers(View new_view, View old_view) {
        leftMembers.keySet().removeIf(new_view::containsMember);
        if (old_view == null) {
            return;
        }
        // rows older than the staleness timeout are ignored when reading, so there is no need to remember them
        long cutoff = getStalenessCutoff();
        leftMembers.values().removeIf(leftAt -> leftAt < cutoff);
        long now = Time.currentTime();
        for (Address addr : View.diff(old_view, new_view)[1]) {
            leftMembers.put(addr, now);
        }
    }

    /**
     * Deletes the rows of members that are no longer in the view and that are allocated to this node.
     * It is skipped while handing over and during quarantine: this node's allocation still lists the members of its old view,
     * so the cleanup after its singleton view was installed could delete the freshly published row of the successor.
     */
    protected void removeAllNotInCurrentView() {
        View local_view = view;
        if (local_view == null || quarantined || handingOver) {
            return;
        }
        String cluster_name = getClusterName();
        try {
            List<PingData> list = readFromDB(getClusterName());
            PingData my_data = list.stream().filter(p -> Objects.equals(p.getAddress(), addr())).findFirst().orElse(null);
            if (my_data == null || my_data.mbrs() == null) {
                return;
            }
            for (PingData data : list) {
                Address addr = data.getAddress();
                // Only delete an entry if it is currently allocated to us, and not someone else
                if (!local_view.containsMember(addr) && my_data.mbrs().contains(addr)) {
                    try (var conn = getConnection()) {
                        addDiscoveryResponseToCaches(addr, data.getLogicalName(), data.getPhysicalAddr());
                        delete(conn, cluster_name, addr);
                    }
                }
            }
        } catch (Exception e) {
            log.error(String.format("%s: failed reading from the DB", local_addr), e);
        }
    }

    /**
     * The infowriter will run on the coordinator only. It will continue to run while this is the coordinator, not only after the view change
     */
    protected synchronized void startInfoWriter() {
        if(info_writer == null || info_writer.isDone())
            info_writer=timer.scheduleWithDynamicInterval(new InfoWriter(info_writer_max_writes_after_view, info_writer_sleep_time) {
                @Override
                public long nextInterval() {
                    if (!is_coord) {
                        return 0;
                    }
                    if (coordinatorWriteFailureSince != 0) {
                        return getRetryInterval();
                    }
                    return staleness_timeout / 4 + Util.random(sleep_interval / 4);
                }
            });
    }

    protected List<PingData> readFromDB(String cluster) throws Exception {
        return readRowsFromDB(cluster).stream().map(PingRow::data).collect(Collectors.toCollection(LinkedList::new));
    }

    /**
     * A row from the table, with the time of its last update in seconds.
     */
    protected record PingRow(PingData data, long lastUpdate) {
    }

    protected List<PingRow> readRowsFromDB(String cluster) throws Exception {
        try(Connection conn=getConnection();
            PreparedStatement ps=prepare(conn, select_all_pingdata_sql, TYPE_FORWARD_ONLY, CONCUR_UPDATABLE)) {
            ps.setString(1, cluster);
            if(log.isTraceEnabled())
                log.trace("%s: SQL for reading: %s", local_addr, ps);
            try(ResultSet resultSet=ps.executeQuery()) {
                reads++;
                List<PingRow> retval=new LinkedList<>();
                Map<Address, Set<Address>> members = new HashMap<>();
                while(resultSet.next()) {
                    String uuid=resultSet.getString(1);
                    String name=resultSet.getString(2);
                    String ip=resultSet.getString(3);
                    boolean coord=resultSet.getBoolean(4);
                    String coordinated_by=resultSet.getString(5);
                    long last_update=resultSet.getLong(6);
                    if (last_update < getStalenessCutoff()) {
                        continue;
                    }
                    Address addr=Util.addressFromString(uuid);
                    IpAddress ip_addr=new IpAddress(ip);
                    PingData data=new PingData(addr, true, name, ip_addr).coord(coord);
                    retval.add(new PingRow(data, last_update));
                    if (coordinated_by != null) {
                        Address coordinate_by_address = Util.addressFromString(coordinated_by);
                        members.computeIfAbsent(coordinate_by_address, address -> new HashSet<>())
                                .add(addr);
                    }
                }
                retval.forEach(r -> r.data().mbrs(members.get(r.data().getAddress())));
                return retval;
            }
        }
    }

    protected void removeStaleEntries() throws Exception {
        try(Connection conn=getConnection();
            PreparedStatement ps=prepare(conn, select_all_pingdata_sql, TYPE_FORWARD_ONLY, CONCUR_UPDATABLE)) {
            ps.setString(1, getClusterName());
            if(log.isTraceEnabled())
                log.trace("%s: SQL for reading: %s", local_addr, ps);
            try(ResultSet resultSet=ps.executeQuery()) {
                reads++;
                while(resultSet.next()) {
                    String uuid=resultSet.getString(1);
                    long last_update=resultSet.getLong(6);
                    if (last_update < getStalenessCutoff()) {
                        Address addr=Util.addressFromString(uuid);
                        delete(conn, getClusterName(), addr);
                    }
                }
            }
        }
    }

    /**
     * Interval for retrying a failed publication of the coordinator row, so there are several attempts before the row expires.
     */
    private long getRetryInterval() {
        return staleness_timeout / 12;
    }

    /**
     * Time without a successful publication of the coordinator row after which a failing coordinator hands over coordination.
     * It is half of the {@link #staleness_timeout}, which leaves time for the health check (polled every
     * {@value #HEALTH_CHECK_INTERVAL_SECONDS} seconds) and for the new coordinator to publish its row before the old row expires.
     */
    private long getQuarantineDelay() {
        return staleness_timeout / 2;
    }

    private long getStalenessCutoff() {
        return TimeUnit.MILLISECONDS.toSeconds(Time.currentTimeMillis() - staleness_timeout);
    }

    @Override
    public void start() throws Exception {
        super.start();
        healthCheckTask = timer.scheduleWithFixedDelay(() -> runHealthCheck(log),
                HEALTH_CHECK_INTERVAL_SECONDS, HEALTH_CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void stop() {
        Future<?> task = healthCheckTask;
        if (task != null) {
            task.cancel(false);
            healthCheckTask = null;
        }
        setQuarantined(false);
        receiveBlocked = false;
        handingOver = false;
        coordinatorWriteFailureSince = 0;
        lastCoordinatorWriteSuccess = 0;
        super.stop();
    }

    protected void runHealthCheck(Log logger) {
        if (view == null) {
            return;
        }
        boolean wasQuarantined = quarantined;
        HealthStatus status = checkQuarantine(queryHealthStatus(), logger);
        boolean statusChanged = status != previousHealthStatus;
        if (statusChanged) {
            previousHealthStatus = status;
            cyclesSinceLastLog = 0;
        }

        if (status == HealthStatus.HEALTHY) {
            if (statusChanged) {
                // Quarantine recovery already completed cache cleanup before reopening traffic.
                if (!wasQuarantined && !notifyHealthRestored(logger)) {
                    previousHealthStatus = HealthStatus.ERROR;
                    return;
                }
                logger.info("Cluster health restored for cluster '%s'.", cluster_name);
            }
            return;
        }

        // For non-healthy states: log on transition and then every HEALTH_CHECK_REPEAT_LOG_CYCLES.
        if (statusChanged || cyclesSinceLastLog >= HEALTH_CHECK_REPEAT_LOG_CYCLES) {
            cyclesSinceLastLog = 0;
            switch (status) {
                case UNHEALTHY -> logger.error("Split-brain detected for cluster '%s'. This node (%s) is in the losing "
                        + "partition and should not be serving requests. Possible causes: (1) nodes within this "
                        + "cluster cannot reach each other over the network — check network connectivity and "
                        + "firewall rules; (2) two separate Keycloak deployments share the same database but use "
                        + "the same cluster name — each deployment must be assigned a distinct cluster name via "
                        + "'cache-embedded-cluster-name'.",
                        cluster_name, local_addr);
                case NO_COORDINATOR -> logger.warn("No coordinator found in the database for cluster '%s'. "
                        + "This is most likely transient and will resolve once a coordinator is elected.", cluster_name);
                case ERROR -> {
                    if (quarantined) {
                        logger.warn("Membership messages for cluster '%s' are blocked after a sustained discovery database failure, "
                                + "waiting for database access (view size: %d).", cluster_name, view.size());
                    } else {
                        logger.warn("Failed to determine cluster health for cluster '%s' from the database. "
                                + "This may indicate a database connectivity issue.", cluster_name);
                    }
                }
                case MULTIPLE_CLUSTERS -> logger.error("Multiple cluster names detected in the JDBC_PING table "
                        + "while the stateless feature is not enabled. "
                        + "Cross-cluster cache invalidation requires the stateless feature to be enabled. "
                        + "Either enable the stateless feature or ensure all nodes use the same cluster name "
                        + "via 'cache-embedded-cluster-name'.");
            }
        } else {
            cyclesSinceLastLog++;
        }
    }

    /**
     * Suppresses publication by the still-running InfoWriter while handing over coordination and during quarantine,
     * except for this node's own row without the coordinator flag. A recovered database must not let
     * this unreachable coordinator advertise itself or overwrite peers' discovery rows using its old view.
     */
    @Override
    protected void writeToDB(PingData data, String cluster) throws SQLException {
        boolean coordinatorPublication = data.isCoord() && Objects.equals(data.getAddress(), local_addr);
        // Finish any in-flight publication before isolation, and keep its failure tracking atomic with that decision.
        lock.lock();
        try {
            // While isolated, only this node's own row is published, and never as a coordinator: neither the rows of other
            // members of the old view nor an advertisement as coordinator may overwrite the rows of the successor.
            if ((quarantined || handingOver) && (data.isCoord() || !Objects.equals(data.getAddress(), local_addr))) {
                log.debug("Skipping discovery publication while this node is isolated.");
                return;
            }
            super.writeToDB(data, cluster);
            if (coordinatorPublication) {
                coordinatorWriteFailureSince = 0;
                lastCoordinatorWriteSuccess = Time.currentTimeMillis();
            }
        } catch (SQLException e) {
            // The coordinator publishes the rows of all members one by one, so any failure starts the clock.
            if (is_coord && coordinatorWriteFailureSince == 0) {
                long now = Time.currentTimeMillis();
                coordinatorWriteFailureSince = now;
                // an old success belongs to an expired row, count from now instead of handing over at the first failure
                if (now - lastCoordinatorWriteSuccess >= staleness_timeout) {
                    lastCoordinatorWriteSuccess = now;
                }
            }
            throw e;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Announces a view without this coordinator, so the remaining members agree on a new coordinator right away
     * instead of waiting for the failure detection to expire. The first member of the old view becomes the coordinator.
     * <p>
     * While the view is sent, this node still sends membership messages but receives none, so that no merge can start.
     * A merge in progress is cancelled first, as its leader casts views without the view handler.
     * The view handler of GMS is paused while the view ID is chosen and the view is sent, so that the ID can't collide
     * with a membership change in flight.
     * It does not wait for the acknowledgements, as they would be dropped. A peer that misses the view is removed by the
     * failure detection, as this node stops sending heartbeats to it once it is a singleton.
     * <p>
     * This only informs the peers; see {@link #suspectPeers()} for this node's own view.
     * It does not use a leave request of the view handler, as GMS would then keep this member out of every later view,
     * including its own singleton view.
     *
     * @param logger the logger for diagnostics
     */
    private void handOverCoordination(Log logger) {
        GMS gms = getProtocolStack().findProtocol(GMS.class);
        if (gms == null || !gms.isCoord()) {
            return;
        }
        receiveBlocked = true;
        CountDownLatch sent = new CountDownLatch(1);
        viewSent = sent;
        ViewHandler<?> viewHandler = gms.getViewHandler();
        boolean suspendedByThisNode = false;
        try {
            if (gms.isMergeInProgress()) {
                // The merge leader casts its view directly and keeps the view handler suspended; the hand-over view must win.
                logger.info("Cancelling the merge in progress for the hand-over of cluster '%s'.", cluster_name);
                gms.cancelMerge();
            }
            // GMS reserves the next view ID in its view handler before it installs the view.
            // Without a pause here, this view could get the same ID as a change in flight, and peers would discard one of them.
            suspendedByThisNode = !viewHandler.suspended();
            viewHandler.suspend();
            viewHandler.waitUntilComplete(HANDOVER_TIMEOUT_MILLIS);
            if (viewHandler.processing()) {
                logger.warn("A membership change is still in progress, relying on failure detection "
                        + "to remove this node from the view of its peers.");
                return;
            }
            View current = gms.view();
            List<Address> remaining = current.getMembers().stream().filter(address -> !address.equals(local_addr)).toList();
            if (remaining.isEmpty()) {
                return;
            }
            View next = new View(remaining.get(0), current.getViewId().getId() + 1, remaining);
            logger.info("Handing over coordination of cluster '%s' from %s to %s by announcing view %s.",
                    cluster_name, local_addr, remaining.get(0), next);
            gms.castViewChangeAndSendJoinRsps(next, null, List.of(), null, null);
            if (!sent.await(HANDOVER_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                logger.warn("The view without this coordinator was not sent within %d ms, relying on failure detection "
                        + "to remove this node from the view of its peers.", HANDOVER_TIMEOUT_MILLIS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            logger.warn("Unable to hand over coordination, relying on failure detection to remove this node from the view of its peers.", e);
        } finally {
            if (suspendedByThisNode && !gms.isMergeInProgress()) {
                viewHandler.resume();
            }
            viewSent = null;
        }
    }

    /**
     * Counterpart of {@link #handOverCoordination}: that tells the peers to continue without this node,
     * but this node discards the view it casts, as it is not a member of it, and stays in its old view.
     * Without this, it would only drop the peers once its failure detection expires, which can take tens of seconds
     * as the peers' membership messages are blocked, and until then it would still act as coordinator of the old view.
     * Suspecting the peers locally makes this node a singleton at once, which is also what the recovery waits for.
     */
    private void suspectPeers() {
        GMS gms = getProtocolStack().findProtocol(GMS.class);
        List<Address> peers = view.getMembers().stream().filter(address -> !address.equals(local_addr)).toList();
        if (gms != null && !peers.isEmpty()) {
            log.debug("%s: suspecting %s to continue as a singleton", local_addr, peers);
            gms.up(new Event(Event.SUSPECT, peers));
        }
    }

    private HealthStatus checkQuarantine(HealthStatus status, Log logger) {
        boolean startQuarantine;
        lock.lock();
        try {
            boolean sustainedFailure = coordinatorWriteFailureSince != 0
                    && Time.currentTimeMillis() - lastCoordinatorWriteSuccess >= getQuarantineDelay();
            startQuarantine = !quarantined && !handingOver && is_coord && view.size() > 1 && sustainedFailure;
            if (startQuarantine) {
                handingOver = true;
            }
        } finally {
            lock.unlock();
        }
        if (startQuarantine) {
            logger.warn("Coordinator %s could not refresh discovery metadata for cluster '%s' for %d ms and its entry expires after %d ms. "
                    + "Handing over coordination and blocking membership messages so a database-connected member can take over.",
                    local_addr, cluster_name, Time.currentTimeMillis() - lastCoordinatorWriteSuccess, staleness_timeout);
            try {
                handOverCoordination(logger);
            } finally {
                setQuarantined(true);
                handingOver = false;
                receiveBlocked = false;
            }
            suspectPeers();
        }
        if (!quarantined) {
            return status;
        }
        // Even if the DB returns early, wait for the singleton view. Lifting the block earlier could let a merge or
        // discovery message preserve the old view after peers have elected a successor, allowing our publications to
        // overwrite discovery rows for members now belonging to that other partition.
        if (view.size() != 1 || status == HealthStatus.ERROR) {
            return HealthStatus.ERROR;
        }
        PhysicalAddress physicalAddress = (PhysicalAddress) down(new Event(Event.GET_PHYSICAL_ADDRESS, local_addr));
        try {
            // Verify writes and republish our physical address for merge discovery, without advertising a coordinator
            // before cache cleanup.
            super.writeToDB(new PingData(local_addr, true, NameCache.get(local_addr), physicalAddress).coord(false),
                    cluster_name);
        } catch (SQLException e) {
            logger.warn("Discovery database is readable but cannot be written; keeping this node isolated.", e);
            return HealthStatus.ERROR;
        }
        // Clear potentially stale values while membership messages and readiness are still blocked; failed cleanup must be retried.
        if (!notifyHealthRestored(logger)) {
            return HealthStatus.ERROR;
        }
        coordinatorWriteFailureSince = 0;
        lastCoordinatorWriteSuccess = 0;
        setQuarantined(false);
        writeAll();
        logger.info("Database access and local caches restored for cluster '%s'. Resuming membership messages, "
                + "this node can merge with its former peers again.", cluster_name);
        return queryHealthStatus();
    }

    private boolean notifyHealthRestored(Log logger) {
        Runnable callback = onHealthRestored;
        if (callback != null) {
            try {
                callback.run();
            } catch (Throwable t) {
                logger.error("onHealthRestored callback failed", t);
                return false;
            }
        }
        return true;
    }

    public void setJpaConnectionProviderFactory(JpaConnectionProviderFactory factory) {
        this.factory = Objects.requireNonNull(factory);
    }

    public Runnable getOnHealthRestored() {
        return onHealthRestored;
    }

    public void setOnHealthRestored(Runnable onHealthRestored) {
        this.onHealthRestored = onHealthRestored;
    }

    // Pick the largest partition first, then order by address to allow for a stable result
    private final static Comparator<PingData> SPLIT_BRAIN_DECIDER = Comparator
            .<PingData, Integer>comparing(p -> p.mbrs() != null ? p.mbrs().size() : 0).reversed()
            .thenComparing(PingData::getAddress);

    /**
     * Detects a network partition and decides if the node belongs to the winning partition.
     * <p>
     * The algorithm performs the following steps
     *
     * <ul>
     *     <li>Reads the data from the database</li>
     *     <li>If an error occurs fetching the data, it returns {@link HealthStatus#ERROR}</li>
     *     <li>Filters out non coordinator members, and members that left the view and did not write their row after that</li>
     *     <li>If no coordinator is found, it return {@link HealthStatus#NO_COORDINATOR}</li>
     *     <li>If multiple coordinators are found, it selects the largest partition, breaking ties by the lowest coordinator {@link UUID}</li>
     *     <li>Finally, it compares if the coordinator is the same as the current view coordinator. If so, it returns {@link HealthStatus#HEALTHY}, otherwise {@link HealthStatus#UNHEALTHY}</li>
     * </ul>
     *
     * @return The {@link HealthStatus}.
     *         Quarantined nodes also return {@link HealthStatus#ERROR}.
     * @see HealthStatus
     */
    public HealthStatus healthStatus() {
        return quarantined ? HealthStatus.ERROR : queryHealthStatus();
    }

    protected HealthStatus queryHealthStatus() {
        try {
            HealthStatus status = readRowsFromDB(cluster_name)
                    .stream()
                    .filter(row -> row.data().isCoord())
                    // ignore a member that left our view, until it writes its row again
                    .filter(row -> {
                        Long leftAt = leftMembers.get(row.data().getAddress());
                        return leftAt == null || row.lastUpdate() > leftAt;
                    })
                    .map(PingRow::data)
                    .sorted(SPLIT_BRAIN_DECIDER)
                    .map(PingData::getAddress)
                    .findFirst()
                    .map(view.getCoord()::equals)
                    .map(isCoordinatorInView -> isCoordinatorInView ? HealthStatus.HEALTHY : HealthStatus.UNHEALTHY)
                    .orElse(HealthStatus.NO_COORDINATOR);

            if (status == HealthStatus.HEALTHY && !allow_multiple_clusters && hasOtherClusters()) {
                return HealthStatus.MULTIPLE_CLUSTERS;
            }
            return status;
        } catch (Exception e) {
            return HealthStatus.ERROR;
        }
    }

    private boolean hasOtherClusters() {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(select_other_clusters_count_sql)) {
            ps.setString(1, cluster_name);
            ps.setLong(2, getStalenessCutoff());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        } catch (Exception e) {
            log.warn("Failed to check for other cluster names in the database.", e);
            return false;
        }
    }

    public enum HealthStatus {
        /**
         * No partition detected or this instance is in the right partition.
         */
        HEALTHY,
        /**
         * Partition detected and this instance is not in the right partition. It should stop handling requests.
         */
        UNHEALTHY,
        /**
         * No coordinator present in the database table.
         */
        NO_COORDINATOR,
        /**
         * If an error occurs when reading from the database.
         */
        ERROR,
        /**
         * Multiple cluster names detected in the database table while the stateless feature is not enabled.
         * Cross-cluster cache invalidation requires the stateless feature.
         */
        MULTIPLE_CLUSTERS
    }
}
