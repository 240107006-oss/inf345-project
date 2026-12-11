# INF 345 Notes API: from a commit to a dashboard

A tiny HTTP service in plain Java (no frameworks, no dependencies), using the built-in
`com.sun.net.httpserver.HttpServer`. The service is small on purpose: the project is the
path that carries it to production.

## What it does

- `GET /`: greeting (text comes from the `GREETING` setting)
- `GET /healthz`: health check (200, fast, no database)
- `GET /notes`: list of notes
- `GET /metrics`: Prometheus metrics (request counter and duration histogram)

## How it gets to production

    commit -> pull request -> CI (tests) -> merge -> build, smoke test, scan, push
           -> ghcr.io/240107006-oss/inf345-project:<commit SHA>
           -> deploy commit (one line in k8s/deployment.yaml) -> Argo CD pulls Git
           -> Pods (readiness first) -> Prometheus -> Grafana dashboard

- **CI** (`.github/workflows/`) runs the tests, builds the image, smoke-tests `/healthz`,
  scans it, and pushes it tagged with the full commit SHA. CI never deploys and holds no
  cluster credentials.
- **Argo CD** (`argocd/application.yaml`) follows `main`, folder `k8s/`, with automated sync,
  `prune` and `selfHeal`. Git is the only way to change what runs.
- **Kubernetes** (`k8s/`): Deployment (2 replicas, non-root, probes on `/healthz`,
  requests and limits), Service, ConfigMap (`PORT`, `GREETING`).
- **Terraform** (`infra/`) describes the service as code (Docker provider, lock file
  committed, no state in Git). **Ansible** (`ansible/`) holds an idempotent playbook.
- **Monitoring** (`monitoring/`, `dashboards/`): Prometheus and Grafana, with the dashboard
  saved as JSON in Git.

## How to run

    ./scripts/run.sh

Listens on the `PORT` environment variable (default `8080`):

    PORT=3000 ./scripts/run.sh

## How to test

    ./scripts/test.sh

Prints `TESTS: 3/3` and exits 0 when everything passes.

## How to deploy

1. Merge to `main`. CI publishes `ghcr.io/240107006-oss/inf345-project:<commit SHA>`.
2. In `k8s/deployment.yaml`, replace the image tag with that full 40-character SHA
   (copy it, never type it). Check first that the image exists.
3. Commit and push (through a pull request). Argo CD pulls the change within three minutes.
4. Check: `kubectl get deployment notes` and `kubectl get pods -l app=notes`.

The secret `API_KEY` is not in Git. Create it on the cluster:

    kubectl create secret generic app-secret --from-literal=API_KEY="$(openssl rand -hex 16)"

## Monitoring

    docker compose -f monitoring/compose.yaml up -d --build

- Prometheus: http://localhost:9090 (Status -> Target health, job `app` must be UP)
- Grafana: http://localhost:3000, dashboard loaded from `dashboards/`: requests per second
  by route, share of 5xx answers, p95 latency, and "is it up".
- The `route` label comes from a fixed list of routes. Any other path becomes `unmatched`,
  so one label can never create unlimited series.

In a cluster, the three `prometheus.io/*` annotations on the Pod template tell Prometheus
where to scrape.

## Infrastructure

    cd infra
    terraform init
    terraform plan

## Language

Java (single-file source launch, requires JDK 11+).

## Rollback

Argo CD deploys what is on the `main` branch, from the `k8s` folder. To roll back, undo the
commit that deployed the bad version, with a new commit:

    git log --oneline -- k8s
    git revert <commit>
    git push

Argo CD deploys the previous version within three minutes. Do not use
`kubectl rollout undo`: self-heal would put the bad version back.

## What I would change for production

- `app-secret` is created by hand; in production I would use a vault with External Secrets,
  so the value has an owner, a rotation and an audit trail.
- Terraform state is local; in production it needs a remote backend with locking.
- Prometheus and Grafana run in Compose; in production they would run in the cluster, with
  alerts on symptoms (error share, p95 latency), not causes.
- Images are scanned, but not signed; I would add an SBOM and a cosign signature, and a
  policy in the cluster that admits only signed images.
