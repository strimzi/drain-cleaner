[![Build Status](https://github.com/strimzi/drain-cleaner/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/strimzi/drain-cleaner/actions/workflows/build.yml?query=branch%3Amain)
[![GitHub release](https://img.shields.io/github/release/strimzi/drain-cleaner.svg)](https://github.com/strimzi/drain-cleaner/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](http://www.apache.org/licenses/LICENSE-2.0)
[![Twitter Follow](https://img.shields.io/twitter/follow/strimziio?style=social)](https://twitter.com/strimziio)
[![Artifact Hub](https://img.shields.io/endpoint?url=https://artifacthub.io/badge/repository/strimzi-drain-cleaner)](https://artifacthub.io/packages/search?repo=strimzi-drain-cleaner)

# Strimzi Drain Cleaner

Strimzi Drain Cleaner is a utility which helps with moving the [Apache Kafka®](https://kafka.apache.org) pods deployed by [Strimzi](https://strimzi.io/) from Kubernetes nodes which are being drained.
It is useful if you want the Strimzi operator to move the pods instead of Kubernetes itself.
The advantage of this approach is that the Strimzi operator makes sure that no partition replicas become under-replicated during the node draining.

> **Compatibility:** Drain Cleaner versions newer than 1.8 support only KRaft-based Kafka clusters.
> For ZooKeeper-based clusters (Strimzi 0.45 and older), use Drain Cleaner 1.8 or older.

To use it:

* Configure your Kafka topics to have replication factor higher than 1 and make sure the `min.insync.replicas` is always set to a number lower than the replication factor.
  Availability of topics with replication factor `1` or with `min.insync.replicas` set to the same value as the replication factor will always be affected when the brokers are restarted.
* Deploy Kafka using Strimzi.
  
```yaml
apiVersion: kafka.strimzi.io/v1
kind: KafkaNodePool
metadata:
  name: controller
  labels:
    strimzi.io/cluster: my-cluster
spec:
  replicas: 3
  roles:
    - controller
  storage:
    type: jbod
    volumes:
      - id: 0
        type: persistent-claim
        size: 100Gi
        deleteClaim: false
  # Uncomment when using the legacy mode
  # template:
  #   podDisruptionBudget:
  #     maxUnavailable: 0
---
apiVersion: kafka.strimzi.io/v1
kind: KafkaNodePool
metadata:
  name: broker
  labels:
    strimzi.io/cluster: my-cluster
spec:
  replicas: 3
  roles:
    - broker
  storage:
    type: jbod
    volumes:
      - id: 0
        type: persistent-claim
        size: 100Gi
        deleteClaim: false
  # Uncomment when using the legacy mode
  # template:
  #   podDisruptionBudget:
  #     maxUnavailable: 0
---
apiVersion: kafka.strimzi.io/v1
kind: Kafka
metadata:
  name: my-cluster
spec:
  kafka:
    listeners:
      - name: plain
        port: 9092
        type: internal
        tls: false
      - name: tls
        port: 9093
        type: internal
        tls: true
    config:
      offsets.topic.replication.factor: 3
      transaction.state.log.replication.factor: 3
      transaction.state.log.min.isr: 2
  entityOperator:
    topicOperator: {}
    userOperator: {}
```

* Deploy the Strimzi Drain Cleaner
* Drain the node with some Kafka broker or controller pods using the [`kubectl drain` command](https://kubernetes.io/docs/tasks/administer-cluster/safely-drain-node/)

## How does it work?

Strimzi Drain Cleaner uses Kubernetes Admission Control features and Validating Web-hooks to find out when something tries to evict the Kafka broker or controller pods.
When it receives the eviction request for one of the Strimzi managed Kafka broker or controller pods, it annotates them with the `strimzi.io/manual-rolling-update` annotation which will tell Strimzi Cluster Operator that this pod needs to be restarted and denies the eviction request.
Denying the eviction request prevents Kubernetes from restarting the Pod on their own based only on the `PodDisruptionBudget` configuration and leaves it to the Strimzi Cluster operator.
Strimzi Cluster Operator will roll it in the next reconciliation using its algorithms which make sure the cluster is available while the Pod is restarted.
Strimzi Cluster Operator will always roll the pods one-by-one regardless of the Pod Disruption Policy settings.
**This is supported from Strimzi 0.21.0.**

### Legacy mode

Different Kubernetes distributions and tools might react differently to the eviction request being denied.
If the tools used by your Kubernetes cluster do not handle it well, you can switch the Drain Cleaner into a _legacy_ mode where the eviction requests will be allowed.
To do so, you have to:
* Edit the Drain Cleaner `Deployment` and set the `STRIMZI_DENY_EVICTION` environment variable to `false`.
* Configure the `PodDisruptionBudgets` for the Kafka brokers and controllers to have `maxUnavailable` set to `0`.
  You can configure this in the `KafkaNodePool` custom resources in `spec.template.podDisruptionBudget.maxUnavailable`.

Once running in the _legacy_ mode, the Drain Cleaner will still annotate the pods with the `strimzi.io/manual-rolling-update` annotation.
But it will allow the eviction request.
The eviction request will be ignored by Kubernetes because of the PodDisruptionBudget having `maxUnavailable` set to `0` and the Pod will be rolled by the Strimzi Cluster Operator.

## Deployment

The Drain Cleaner handles eviction requests for Kafka broker and controller pods in the namespaces it watches.

> **Upgrade note:** `STRIMZI_DRAIN_KAFKA` has been removed. If you previously set it to `false`, Drain Cleaner will resume handling Kafka pod evictions after you upgrade.

You can also limit the namespaces that the Drain Cleaner watches by setting the `STRIMZI_DRAIN_NAMESPACES` environment variable to a comma-separated list of namespace names.
When this variable is set to a non-empty value, the Drain Cleaner will only process eviction requests for Strimzi pods in the specified namespaces.
When empty (the default), the Drain Cleaner will watch all namespaces.
When installing the Drain Cleaner using the Helm Chart, you can use the `drainNamespaces` option to configure the list of namespaces.
For a non-empty list, the Helm Chart sets `STRIMZI_DRAIN_NAMESPACES`, creates a `Role` and `RoleBinding` in each listed namespace instead of a `ClusterRole` and `ClusterRoleBinding`, and by default limits webhook calls to those namespaces.
If you set `webhook.namespaceSelector`, the API server uses that selector instead, even if it matches namespaces outside `drainNamespaces`.
An explicit `webhook.namespaceSelector: {}` matches all namespaces. Neither override changes the namespaces Drain Cleaner handles or its RBAC.

When the eviction request is denied, the Drain Cleaner returns an HTTP error status code to Kubernetes. By default, it returns `500`.
If a different status code works better with the tooling used by your Kubernetes cluster, you can edit the `Deployment` by setting the `STRIMZI_DENY_EVICTION_STATUS_CODE` environment variable.

When using `STRIMZI_DENY_EVICTION_STATUS_CODE=429`, drain tooling that retries evictions by pod name without setting `deleteOptions.preconditions.uid` (such as `kubectl drain` or GKE node pool upgrades) can send a stale eviction retry to a newly created replacement pod after Strimzi Cluster Operator rolls it.
You can opt in to ignoring UID-less eviction requests for recently created unannotated pods by setting the `STRIMZI_DENY_EVICTION_MIN_POD_AGE_SECONDS` environment variable to a positive number of seconds (default `0`, disabled).
When enabled and an unannotated pod is younger than this threshold, Drain Cleaner skips annotating it and denies the eviction with HTTP `404` (`NotFound`) so the drain loop exits cleanly after the single roll.


### On OpenShift

On OpenShift, you can have the certificates needed for the web-hook generated automatically and injected into the pod / web-hook configuration.
To install the Drain Cleaner on OpenShift, use the `./install/openshift` directory:

```
kubectl apply -f ./install/openshift
```

### On Kubernetes with CertManager

On Kubernetes, when you use Cert Manager, you can have the certificates needed for the web-hook generated automatically and injected into the pod / web-hook configuration.
To install the Drain Cleaner on Kubernetes with installed CertManager, use the `./install/certmanager` directory:

```
kubectl apply -f ./install/certmanager
```

### On Kubernetes without CertManager

On Kubernetes, when you do not use Cert Manager, the certificates needed for the web-hook need to be generated manually.
Follow the instructions in the `./install/kubernetes` directory to generate and install the certificates.

### On Kubernetes using Helm Chart

On Kubernetes, you can also use Helm to install Strimzi Drain Cleaner using our Helm Chart.
The Helm Chart can be used to install it both with Cert Manager support and with your own certificates.

### Network access

In production, the `/drainer` webhook is served only over HTTPS on port `8443`.
Quarkus SmallRye Health serves the Kubernetes liveness (`/q/health/live`) and readiness (`/q/health/ready`) probes on the separate HTTP management listener on port `8080`.

### Certificate renewals

By default, the Drain Cleaner deployment is watching the Kubernetes secret with TLS certificates for changes such as certificate renewals.
If it detects such change, it will restart itself to reload the TLS certificate.
The Drain Cleaner installation files enable this by default.
But you can disable this by setting the `STRIMZI_CERTIFICATE_WATCH_ENABLED` environment variable to `false`.

When enabled, can also use the following environment variables to configure the detailed behavior:

| Environment Variable                     | Description                                                                               | Default                 |
|------------------------------------------|-------------------------------------------------------------------------------------------|-------------------------|
| `STRIMZI_CERTIFICATE_WATCH_ENABLED`      | Enables or disables the certificate watch                                                 | false                   |
| `STRIMZI_CERTIFICATE_WATCH_NAMESPACE`    | The namespace where the Drain Cleaner is deployed and where the certificate secret exists | `strimzi-drain-cleaner` |
| `STRIMZI_CERTIFICATE_WATCH_POD_NAME`     | The Drain Cleaner Pod name                                                                |                         |
| `STRIMZI_CERTIFICATE_WATCH_SECRET_NAME`  | The name of the secret with TLS certificates                                              | `strimzi-drain-cleaner` |
| `STRIMZI_CERTIFICATE_WATCH_SECRET_KEYS`  | The list of fields inside the secret which contain the TLS certificates                   | `tls.crt,tls.key`       |

The best way to configure `STRIMZI_CERTIFICATE_WATCH_NAMESPACE` and `STRIMZI_CERTIFICATE_WATCH_POD_NAME` is using the [Kubernetes Downward API](https://kubernetes.io/docs/concepts/workloads/pods/downward-api/).

## Customizing the Quarkus Kubernetes Client

The [Quarkus Kubernetes Client](https://quarkus.io/guides/kubernetes-client) is used by the Drain Cleaner to interact with the Kubernetes API and the following properties can be overridden when starting the application:

| Environment Variable                           | Description                                                                               |
| ---------------------------------------------- | ----------------------------------------------------------------------------------------- |
| `QUARKUS_KUBERNETES_CLIENT_CONNECTION_TIMEOUT` | Maximum amount of time to wait for a connection with the API server to be established     |
| `QUARKUS_KUBERNETES_CLIENT_REQUEST_TIMEOUT`    | Maximum amount of time to wait for a request to the API server to be completed            |

As an example, to set the connection timeout to 10 seconds and the request timeout to 20 seconds, one can inject the following environment variables into the Drain Cleaner `Deployment`:

```yaml
# strimzi-drain-cleaner Deployment
env:
  - name: QUARKUS_KUBERNETES_CLIENT_CONNECTION_TIMEOUT
    value: "10000"
  - name: QUARKUS_KUBERNETES_CLIENT_REQUEST_TIMEOUT
    value: "20000"
```

> **Note**: When configuring the timeout values, it is important to update the `timeoutSeconds` in the `ValidatingWebhookConfiguration` to be larger than the sum of your connection and request timeout values to ensure the API server doesn't timeout the webhook before Drain Cleaner completes its Kubernetes API operations.

## Logging

Drain Cleaner writes plain text logs to standard output.
JSON console logs can be enabled without rebuilding the image.
The format stays on the Quarkus default unless `QUARKUS_LOG_CONSOLE_JSON_LOG_FORMAT` is set.

| Environment Variable                  | Description                                                         | Default   |
|---------------------------------------|---------------------------------------------------------------------|-----------|
| `QUARKUS_LOG_CONSOLE_JSON_ENABLED`    | Enables JSON console logging.                                       | `false`   |
| `QUARKUS_LOG_CONSOLE_JSON_LOG_FORMAT` | JSON log format. Supported values are `default`, `ecs`, and `gcp`.  | `default` |

To use the [Elastic Common Schema (ECS)](https://www.elastic.co/docs/reference/ecs) format, set both variables:

```yaml
env:
  - name: QUARKUS_LOG_CONSOLE_JSON_ENABLED
    value: "true"
  - name: QUARKUS_LOG_CONSOLE_JSON_LOG_FORMAT
    value: "ecs"
```

## See it in action

You can easily test how it works:
* Install Strimzi on your cluster
* Deploy Kafka cluster
* Install the Drain Cleaner
* Drain one of the Kubernetes nodes with one of the Kafka broker or controller pods
    ```
    kubectl drain <worker-node> --delete-emptydir-data --ignore-daemonsets --timeout=6000s --force
    ```
* Watch how it works:
    * The `kubectl drain` command will cordon the worker node and trigger the eviction of the Kafka broker and controller pods running on it.
      It will evict the Pods that can be evicted and eventually fail because Drain Cleaner denied the eviction of the Kafka broker and controller pods
      ```
      kubectl drain <worker-node> --delete-emptydir-data --ignore-daemonsets --timeout=6000s
      <worker-node> cordoned
      evicting pod myproject/my-cluster-kafka-1
      evicting pod myproject/my-cluster-entity-operator-8499d956cb-r8b5t
      ...
      pod/my-cluster-entity-operator-8499d956cb-r8b5t evicted
      ...
      There are pending pods in node "<worker-node>" when an error occurred: error when evicting pods/"my-cluster-kafka-1" -n "myproject": admission webhook "strimzi-drain-cleaner.strimzi.io" denied the request: The pod will be rolled by the Strimzi Cluster Operator
      pod/my-cluster-controllers-1
      error: unable to drain node "<worker-node>" due to error:error when evicting pods/"my-cluster-kafka-1" -n "myproject": admission webhook "strimzi-drain-cleaner.strimzi.io" denied the request: The pod will be rolled by the Strimzi Cluster Operator, continuing command...
      There are pending nodes to be drained:
      <worker-node>
      error when evicting pods/"my-cluster-kafka-1" -n "myproject": admission webhook "strimzi-drain-cleaner.strimzi.io" denied the request: The pod will be rolled by the Strimzi Cluster Operator
      ```
    * The Drain Cleaner log should show how it gets the eviction events
    * Strimzi Cluster Operator log should show how it rolls the pods which are being evicted
    * Once the Pods are restarted, you can retry the `kubectl drain` command and it should succeed
      ```
      kubectl drain <worker-node> --delete-emptydir-data --ignore-daemonsets --timeout=6000s
      <worker-node> already cordoned
      Warning: ignoring DaemonSet-managed Pods: ...
      <worker-node> drained
      ```

## Getting help

If you encounter any issues while using Strimzi, you can get help using:

- [#strimzi channel on CNCF Slack](https://slack.cncf.io/)
- [Strimzi Users mailing list](https://lists.cncf.io/g/cncf-strimzi-users/topics)
- [GitHub Discussions](https://github.com/orgs/strimzi/discussions)

## Contributing

You can contribute by raising any issues you find and/or fixing issues by opening Pull Requests.
All bugs, tasks or enhancements are tracked as [GitHub issues](https://github.com/strimzi/drain-cleaner/issues).

The [development documentation](./development-docs) describe how to build, test and release Strimzi Drain Cleaner.

## License

Strimzi is licensed under the [Apache License](./LICENSE), Version 2.0

## Container signatures

Strimzi Drain Cleaner container images are signed using the [`cosign` tool](https://github.com/sigstore/cosign).
From the 1.5.0 release, the container images are signed using the keyless signing.
To verify the container signature, you can run the following command:

```
cosign verify --certificate-identity-regexp='https://github.com/strimzi/.*' \
    --certificate-oidc-issuer='https://token.actions.githubusercontent.com' \
    quay.io/strimzi/drain-cleaner:latest
```

From 1.0.0 until the 1.4.0 release, the container images were signed using a custom key.
To verify the container, you can copy the following public key into a file:

```
-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAET3OleLR7h0JqatY2KkECXhA9ZAkC
TRnbE23Wb5AzJPnpevvQ1QUEQQ5h/I4GobB7/jkGfqYkt6Ct5WOU2cc6HQ==
-----END PUBLIC KEY-----
```

And use it to verify the signature:

```
cosign verify --key strimzi.pub quay.io/strimzi/drain-cleaner:latest --insecure-ignore-tlog=true
```

## Software Bill of Materials (SBOM)

From the 1.0.0 release, Strimzi Drain Cleaner publishes the software bill of materials (SBOM) of our containers.
The SBOMs are published as an archive with `SPDX-JSON` and `Syft-Table` formats signed using cosign.
For releases, they are also pushed into the container registry.
To verify the SBOM signatures, please use the Strimzi public key:

```
-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAET3OleLR7h0JqatY2KkECXhA9ZAkC
TRnbE23Wb5AzJPnpevvQ1QUEQQ5h/I4GobB7/jkGfqYkt6Ct5WOU2cc6HQ==
-----END PUBLIC KEY-----
```

You can use it to verify the signature of the SBOM files with the following command:

```
cosign verify-blob --key cosign.pub --bundle <SBOM-file>.bundle --insecure-ignore-tlog=true <SBOM-file>
```

## Artifact attestations

Strimzi Drain Cleaner release archives, container images and the Helm Chart are published with [GitHub artifact attestations](https://docs.github.com/en/actions/security-for-github-actions/using-artifact-attestations/using-artifact-attestations-to-establish-provenance-for-builds) containing [SLSA build provenance](https://slsa.dev/provenance/v1) and, for container images, an [SPDX](https://spdx.dev/) SBOM.
The attestations are signed keylessly with [Sigstore](https://www.sigstore.dev/) using the GitHub Actions OIDC identity, so no public key is needed to verify them.
They are created by the shared [Strimzi GitHub Actions](https://github.com/strimzi/github-actions) workflows, so the `--signer-repo strimzi/github-actions` option is required when verifying them.
You can verify them with the [GitHub CLI](https://cli.github.com/).

To verify a release archive downloaded from the GitHub release page:

```
gh attestation verify strimzi-drain-cleaner-<version>.tar.gz --repo strimzi/drain-cleaner --signer-repo strimzi/github-actions
```

Each GitHub release also contains the attestation bundle `release-<version>.intoto.jsonl`.
You can use it to verify the archive without querying the GitHub Attestation API:

```
gh attestation verify strimzi-drain-cleaner-<version>.tar.gz --bundle release-<version>.intoto.jsonl --repo strimzi/drain-cleaner --signer-repo strimzi/github-actions
```

Container images are attested per architecture, so use the architecture-specific tag (for example `-amd64`, `-arm64`, `-ppc64le` or `-s390x`) or its digest instead of the multi-architecture tag.
To verify the build provenance of a container image:

```
gh attestation verify oci://quay.io/strimzi/drain-cleaner:<version>-amd64 --repo strimzi/drain-cleaner --signer-repo strimzi/github-actions
```

To verify the SBOM attestation of a container image:

```
gh attestation verify oci://quay.io/strimzi/drain-cleaner:<version>-amd64 --repo strimzi/drain-cleaner --signer-repo strimzi/github-actions --predicate-type https://spdx.dev/Document/v2.3
```

To verify the Helm Chart published as an OCI artifact:

```
gh attestation verify oci://quay.io/strimzi-helm/strimzi-drain-cleaner:<version> --repo strimzi/drain-cleaner --signer-repo strimzi/github-actions
```
