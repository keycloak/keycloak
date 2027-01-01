#!/usr/bin/env bash
# Post-processes the chart emitted by quarkus-helm so it covers things the
# extension cannot express today.
#
# CRDs: quarkus-operator-sdk-helm adds them to the chart's crds/ directory
# during the build, which Helm installs unconditionally. Move
# them into templates/ wrapped in a {{ if .Values.crds.enabled }} guard so
# users can manage CRDs out-of-band. Templated CRDs are deleted on helm
# uninstall, which also deletes every Keycloak custom resource in the cluster,
# so crds.keep adds helm.sh/resource-policy: keep to them. It is off by
# default, which matches the kubectl install.
set -euo pipefail

CHART_DIR="${1:?usage: post-process-helm-chart.sh <chart-dir>}"
CRDS_DIR="${CHART_DIR}/crds"
TEMPLATES_CRDS_DIR="${CHART_DIR}/templates/crds"
VALUES_FILE="${CHART_DIR}/values.yaml"
TEMPLATES_DIR="${CHART_DIR}/templates"

if [[ -d "${CRDS_DIR}" ]]; then
  mkdir -p "${TEMPLATES_CRDS_DIR}"
  shopt -s nullglob
  for crd in "${CRDS_DIR}"/*.yml "${CRDS_DIR}"/*.yaml; do
    dest="${TEMPLATES_CRDS_DIR}/$(basename "${crd}")"
    if grep -q '^  annotations:' "${crd}"; then
      echo "post-process-helm-chart: ${crd} already has metadata.annotations; add the crds.keep annotation to them" >&2
      exit 1
    fi
    {
      echo '{{- if .Values.crds.enabled }}'
      awk '
        { print }
        /^metadata:/ && !done {
          print "  {{- if .Values.crds.keep }}"
          print "  annotations:"
          print "    helm.sh/resource-policy: keep"
          print "  {{- end }}"
          done = 1
        }
      ' "${crd}"
      echo '{{- end }}'
    } > "${dest}"
    rm "${crd}"
  done
  rmdir "${CRDS_DIR}" 2>/dev/null || true
  echo "post-process-helm-chart: wrapped CRDs into ${TEMPLATES_CRDS_DIR}"
fi

if ! grep -q '^crds:' "${VALUES_FILE}" 2>/dev/null; then
  printf '\ncrds:\n  enabled: true\n  keep: false\n' >> "${VALUES_FILE}"
fi

# Replace {{ $.Chart.Name }} with the fixed operator name across all templates
for tmpl in "${TEMPLATES_DIR}"/*.yaml "${TEMPLATES_DIR}"/*.yml; do
  [[ -f "${tmpl}" ]] || continue
  tmp="${tmpl}.tmp"
  sed -e 's/{{ \$\.Chart\.Name }}/keycloak-operator/g' \
      -e 's/{{ \.Chart\.Name }}/keycloak-operator/g' "${tmpl}" > "${tmp}"
  mv "${tmp}" "${tmpl}"
done
echo "post-process-helm-chart: replaced Chart.Name references in templates"

# Optional scheduling settings for the operator pod. They are rendered only when set, so by default the
# Deployment is the same as the one generated for the other install methods. quarkus-helm cannot add fields
# that are missing from the generated Deployment, and adding them to src/main/kubernetes/kubernetes.yml would
# change the kustomize and OLM manifests as well.
DEPLOYMENT_TEMPLATE="${TEMPLATES_DIR}/deployment.yaml"
SCHEDULING_FILE="$(mktemp)"
trap 'rm -f "${SCHEDULING_FILE}"' EXIT
cat > "${SCHEDULING_FILE}" <<'EOF'
      {{- with .Values.operator.affinity }}
      affinity:
        {{- toYaml . | nindent 8 }}
      {{- end }}
      {{- with .Values.operator.nodeSelector }}
      nodeSelector:
        {{- toYaml . | nindent 8 }}
      {{- end }}
      {{- with .Values.operator.tolerations }}
      tolerations:
        {{- toYaml . | nindent 8 }}
      {{- end }}
EOF
if ! grep -q '.Values.operator.affinity' "${DEPLOYMENT_TEMPLATE}"; then
  if ! grep -q '^      serviceAccountName:' "${DEPLOYMENT_TEMPLATE}"; then
    echo "post-process-helm-chart: serviceAccountName not found in ${DEPLOYMENT_TEMPLATE}" >&2
    exit 1
  fi
  awk -v block_file="${SCHEDULING_FILE}" '
    /^      serviceAccountName:/ {
      while ((getline line < block_file) > 0) print line
    }
    { print }
  ' "${DEPLOYMENT_TEMPLATE}" > "${DEPLOYMENT_TEMPLATE}.tmp"
  mv "${DEPLOYMENT_TEMPLATE}.tmp" "${DEPLOYMENT_TEMPLATE}"
  echo "post-process-helm-chart: added affinity, nodeSelector and tolerations to the Deployment template"
fi

if ! grep -q '^  affinity:' "${VALUES_FILE}"; then
  awk '
    { print }
    /^operator:/ { print "  affinity: {}"; print "  nodeSelector: {}"; print "  tolerations: []" }
  ' "${VALUES_FILE}" > "${VALUES_FILE}.tmp"
  mv "${VALUES_FILE}.tmp" "${VALUES_FILE}"
  echo "post-process-helm-chart: added affinity, nodeSelector and tolerations defaults to values.yaml"
fi
