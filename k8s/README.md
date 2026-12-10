# Kubernetes (meterflow/k8s/)

> **Local-only.** These manifests are for a local cluster (kind /
> minikube / Docker Desktop). There is no cloud deployment, no
> container-registry push, no Ingress, and no domain. The one-command
> local demo path is `docker compose up` from the repo root.

Deployments + Services for the ingestion API and the aggregation
worker. Apply with `kubectl apply -k k8s/` (after creating the
`meterflow-db` Secret — see the comment in `manifests.yaml`).

Both deployables run the same image with a different role selected
by env (`METERFLOW_AGGREGATION_MODE`): the app ingests, the worker
aggregates (ADR-0011). The worker's Service exists so Prometheus can
scrape it; it has no business API.

What is deliberately NOT here: Postgres, Kafka, and Redis. In a local
cluster those are provided by the cluster itself (e.g. StatefulSets
or platform services run in the same local cluster); no managed cloud
service is used. The ConfigMap holds the
addresses. There is no Ingress — for a local cluster, add your own
ingress in front of `meterflow-app:8080` if you need one; none is
provided and no domain is configured. Images are local
(`meterflow:0.1.0`): build locally and load into your local cluster
(e.g. `kind load docker-image meterflow:0.1.0`); do not push to a
registry — see `manifests.yaml`.

## Scaling (ADR-0012)

`k8s/scaling.yaml` adds HPAs (2–6 replicas, CPU 70% / memory 80%) for
the app and the aggregation worker, plus PodDisruptionBudgets
(`minAvailable: 1`). The Deployments also set
`terminationGracePeriodSeconds: 45` to match
`server.shutdown=graceful`. Partition math matters here: `usage-events`
has 3 partitions and the listener concurrency is 3, so adding app
replicas adds REST ingest capacity, not consumer parallelism — raise
the partition count (and listener concurrency to match) before adding
replicas if Kafka consumption is the bottleneck. Scaling on consumer
lag needs a Prometheus adapter for HPA custom metrics; that is a
documented next step in `docs/scalability.md`.
