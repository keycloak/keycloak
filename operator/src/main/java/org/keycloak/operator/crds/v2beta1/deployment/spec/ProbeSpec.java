package org.keycloak.operator.crds.v2beta1.deployment.spec;


import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import io.sundr.builder.annotations.Buildable;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Buildable(editableEnabled = false, builderPackage = "io.fabric8.kubernetes.api.builder")
public class ProbeSpec {

    @JsonProperty("periodSeconds")
    private Integer probePeriodSeconds;

    @JsonProperty("failureThreshold")
    private Integer probeFailureThreshold;

    @JsonProperty("initialDelaySeconds")
    @JsonPropertyDescription("Number of seconds to wait after the container has started before the probe is initiated. If not set, the Kubernetes default is used.")
    private Integer probeInitialDelaySeconds;

    @JsonProperty("timeoutSeconds")
    @JsonPropertyDescription("Number of seconds after which the probe times out. If not set, the Kubernetes default is used.")
    private Integer probeTimeoutSeconds;

    public Integer getProbeFailureThreshold() {return probeFailureThreshold;}
    public void setProbeFailureThreshold(Integer probeFailureThreshold) {this.probeFailureThreshold = probeFailureThreshold;}
    public Integer getProbePeriodSeconds() {return probePeriodSeconds;}
    public void setProbePeriodSeconds(Integer probePeriodSeconds) {this.probePeriodSeconds = probePeriodSeconds;}
    public Integer getProbeInitialDelaySeconds() {return probeInitialDelaySeconds;}
    public void setProbeInitialDelaySeconds(Integer probeInitialDelaySeconds) {this.probeInitialDelaySeconds = probeInitialDelaySeconds;}
    public Integer getProbeTimeoutSeconds() {return probeTimeoutSeconds;}
    public void setProbeTimeoutSeconds(Integer probeTimeoutSeconds) {this.probeTimeoutSeconds = probeTimeoutSeconds;}
}
