#!/bin/sh
# Applies the files next to this script to OpenSearch (run by the opensearch-setup Job on every
# sync). Every call is idempotent: Git is the source, OpenSearch follows it.
set -eu
OS=https://opensearch-cluster-master.monitoring.svc.cluster.local:9200
F=/setup
# The demo certificate is issued for node-0.example.com (ADR-0020 §2), hence -k.
os() { curl -sS -k -u "$OS_USER:$OS_PASSWORD" -H 'Content-Type: application/json' "$@"; }

# OpenSearch may still be starting (fresh cluster, profile switch): wait up to 10 minutes.
i=0
until os -f -o /dev/null "$OS/_cluster/health?wait_for_status=yellow&timeout=5s"; do
  i=$((i + 1)); [ "$i" -lt 120 ] || { echo "OpenSearch not reachable"; exit 1; }
  sleep 5
done

# Index template: daily indices that Fluent Bit creates get no replica (one node, ADR-0020 §2).
echo "template identity-provider"
os -f -X PUT "$OS/_index_template/identity-provider" -d @"$F/template-identity-provider.json"; echo
# Indices created before the template.
os -X PUT "$OS/identity-provider-*/_settings" -d '{"index":{"number_of_replicas":0}}'; echo

# ISM policy $1 from policy-$1.json, for the index patterns $2...: create it, or update it
# (an update needs the current _seq_no and _primary_term), then attach it to existing indices.
# ism_template in the file attaches it to indices created later.
policy() {
  id=$1; shift
  cur=$(os "$OS/_plugins/_ism/policies/$id")
  seq=$(echo "$cur" | sed -n 's/.*"_seq_no":\([0-9]*\).*/\1/p')
  term=$(echo "$cur" | sed -n 's/.*"_primary_term":\([0-9]*\).*/\1/p')
  echo "policy $id (seq_no: ${seq:-new})"
  if [ -n "$seq" ]; then
    os -f -X PUT "$OS/_plugins/_ism/policies/$id?if_seq_no=$seq&if_primary_term=$term" -d @"$F/policy-$id.json"; echo
  else
    os -f -X PUT "$OS/_plugins/_ism/policies/$id" -d @"$F/policy-$id.json"; echo
  fi
  for p in "$@"; do
    # Not managed yet: attach. Already managed: listed under failed_indices, then moved to
    # the policy's latest version by change_policy (asynchronous, between states).
    os -X POST "$OS/_plugins/_ism/add/$p" -d "{\"policy_id\":\"$id\"}"; echo
    os -X POST "$OS/_plugins/_ism/change_policy/$p" -d "{\"policy_id\":\"$id\"}"; echo
  done
}
policy logs-7d "identity-provider-*" "security-auditlog-*"
policy traces-3d "jaeger-span-*" "jaeger-service-*"
