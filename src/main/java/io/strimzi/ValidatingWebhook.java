/*
 * Copyright Strimzi authors.
 * License: Apache License 2.0 (see the file LICENSE or http://apache.org/licenses/LICENSE-2.0.html).
 */
package io.strimzi;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.admission.v1.AdmissionRequest;
import io.fabric8.kubernetes.api.model.admission.v1.AdmissionReview;
import io.fabric8.kubernetes.api.model.admission.v1.AdmissionReviewBuilder;
import io.fabric8.kubernetes.api.model.policy.v1.Eviction;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Collections;
import java.util.stream.Collectors;

@Path("/drainer")
public class ValidatingWebhook {
    private static final Logger LOG = LoggerFactory.getLogger(ValidatingWebhook.class);

    private static final Pattern KAFKA_PATTERN = Pattern.compile(".+-kafka");
    private static final String STRIMZI_LABEL_KEY = "strimzi.io/name";

    @ConfigProperty(name = "strimzi.deny.eviction")
    boolean denyEviction;

    @ConfigProperty(name = "strimzi.deny.eviction.status.code", defaultValue = "500")
    int denyEvictionStatusCode;

    @ConfigProperty(name = "strimzi.deny.eviction.min.pod.age.seconds", defaultValue = "0")
    int minPodAgeSeconds;

    @ConfigProperty(name = "strimzi.drain.namespaces")
    Optional<String> drainNamespaces;

    @Inject
    KubernetesClient client;

    private List<String> parsedDrainNamespaces = Collections.emptyList();

    // Default constructor => used in production
    @SuppressWarnings("unused")
    public ValidatingWebhook() {
    }

    // Parametrized constructor => used in tests
    public ValidatingWebhook(KubernetesClient client, boolean denyEviction) {
        this(client, denyEviction, 500, 0);
    }

    // Parametrized constructor with configurable deny eviction status code => used in tests
    public ValidatingWebhook(KubernetesClient client, boolean denyEviction, int denyEvictionStatusCode) {
        this(client, denyEviction, denyEvictionStatusCode, 0);
    }

    // Parametrized constructor with configurable deny eviction status code and min pod age => used in tests
    public ValidatingWebhook(KubernetesClient client, boolean denyEviction, int denyEvictionStatusCode, int minPodAgeSeconds) {
        this.client = client;
        this.denyEviction = denyEviction;
        this.denyEvictionStatusCode = denyEvictionStatusCode;
        this.minPodAgeSeconds = minPodAgeSeconds;
        this.drainNamespaces = Optional.empty();
        initializeNamespaces();
    }

    // Parametrized constructor for tests with namespace filtering
    public ValidatingWebhook(KubernetesClient client, boolean denyEviction, String drainNamespaces) {
        this.client = client;
        this.denyEviction = denyEviction;
        this.denyEvictionStatusCode = 500;
        this.minPodAgeSeconds = 0;
        this.drainNamespaces = Optional.ofNullable(drainNamespaces);
        initializeNamespaces();
    }

    @PostConstruct
    public void initializeNamespaces() {
        if (!drainNamespaces.isPresent() || drainNamespaces.get().trim().isEmpty() || drainNamespaces.get().trim().equals("*")) {
            parsedDrainNamespaces = Collections.emptyList();
            LOG.info("Drain Cleaner will watch all namespaces");
        } else {
            parsedDrainNamespaces = Arrays.stream(drainNamespaces.get().split(","))
                    .map(String::trim)
                    .filter(ns -> !ns.isEmpty())
                    .collect(Collectors.toList());
            LOG.info("Drain Cleaner will watch namespaces: {}", parsedDrainNamespaces);
        }
    }

    private EvictionRequest extractEviction(AdmissionRequest request)    {
        if (request.getObject() instanceof Eviction eviction) {
            LOG.debug("Received Eviction request of version v1");

            // Extract the UID from preconditions if set
            String uid = eviction.getDeleteOptions() != null && eviction.getDeleteOptions().getPreconditions() != null ? eviction.getDeleteOptions().getPreconditions().getUid() : null;

            return new EvictionRequest(eviction.getMetadata().getName(), eviction.getMetadata().getNamespace(), uid);
        } else if (request.getObject() instanceof io.fabric8.kubernetes.api.model.policy.v1beta1.Eviction eviction) {
            LOG.debug("Received Eviction request of version v1beta1");

            // Extract the UID from preconditions if set
            String uid = eviction.getDeleteOptions() != null && eviction.getDeleteOptions().getPreconditions() != null ? eviction.getDeleteOptions().getPreconditions().getUid() : null;

            return new EvictionRequest(eviction.getMetadata().getName(), eviction.getMetadata().getNamespace(), uid);
        } else {
            return null;
        }
    }

    private boolean matchingLabel(Map<String, String> labels) {
        if (labels != null && labels.get(STRIMZI_LABEL_KEY) != null
                && "Kafka".equals(labels.get("strimzi.io/kind"))) {
            return KAFKA_PATTERN.matcher(labels.get(STRIMZI_LABEL_KEY)).matches();
        } else {
            return false;
        }
    }

    private boolean matchingUuid(String evictionUuid, String podUuid) {
        if (evictionUuid == null || evictionUuid.equals(podUuid))   {
            return true;
        } else {
            LOG.warn("The UUID {} from the eviction request does not match the UUID of the current pod {}. The request might be old and should be ignored.", evictionUuid, podUuid);
            return false;
        }
    }

    private boolean isNamespaceWatched(String namespace) {
        return parsedDrainNamespaces.isEmpty() || parsedDrainNamespaces.contains(namespace);
    }

    @POST
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public AdmissionReview webhook(AdmissionReview review) {
        LOG.debug("Received AdmissionReview request: {}", review);

        AdmissionRequest request = review.getRequest();
        EvictionRequest eviction = extractEviction(request);

        if (eviction != null) {
            String name = eviction.name();
            String namespace = eviction.namespace();

            if (namespace == null) {
                // Some applications (see https://github.com/strimzi/drain-cleaner/issues/34) might send the eviction
                // request without the namespace. In such case, we use the namespace form the AdmissionRequest.
                LOG.warn("There is no namespace in the Eviction request - trying to use namespace of the Admission request");
                namespace = request.getNamespace();
            }

            if (name == null || namespace == null) {
                LOG.warn("Failed to decode pod name or namespace from the eviction webhook (pod: {}, namespace: {})", name, namespace);
            } else if (!isNamespaceWatched(namespace)) {
                LOG.debug("Ignoring eviction request for Pod {} in namespace {} - namespace not in watch list", name, namespace);
            } else {
                Pod pod = client.pods().inNamespace(namespace).withName(name).get();

                if (pod != null) {
                    if (matchingLabel(pod.getMetadata().getLabels())) {
                        LOG.info("Received eviction webhook for Pod {} in namespace {}", name, namespace);

                        if (matchingUuid(eviction.uid(), pod.getMetadata().getUid())) {
                            return handlePodEviction(request, eviction, pod, name, namespace);
                        }
                    } else {
                        LOG.info("Received eviction event which does not match any relevant pods.");
                    }
                } else {
                    LOG.warn("No pod has been found with name {} in namespace {}", name, namespace);
                }
            }
        } else {
            LOG.warn("Weird, this does not seem to be an Eviction webhook");
        }

        // Does not seem like a request for us, but we will allow it if some other tool makes some sense of it
        return allowRequest(request);
    }

    private AdmissionReview handlePodEviction(AdmissionRequest request, EvictionRequest eviction, Pod pod, String name, String namespace) {
        if (isStaleRetryForRecentlyCreatedPod(eviction, pod)) {
            LOG.info("Denying stale eviction request for recently created Pod {} in namespace {}", name, namespace);
            return denyRecentlyCreatedPodRequest(request);
        }

        annotatePodForRestart(pod, request.getDryRun());

        // The Pod should be rolled by the Strimzi Cluster Operator
        //     => depending on the configuration, we deny or allow the eviction
        if (denyEviction) {
            LOG.info("Denying request for eviction of Pod {} in namespace {}", name, namespace);
            return denyRequest(request);
        } else {
            LOG.info("Allowing request for eviction of Pod {} in namespace {}", name, namespace);
            return allowRequest(request);
        }
    }

    private boolean isStaleRetryForRecentlyCreatedPod(EvictionRequest eviction, Pod pod) {
        if (!denyEviction || eviction.uid() != null || minPodAgeSeconds <= 0) {
            return false;
        }
        if (isAlreadyAnnotatedForRestart(pod)) {
            return false;
        }

        String creationTimestamp = pod.getMetadata() != null ? pod.getMetadata().getCreationTimestamp() : null;
        if (creationTimestamp == null || creationTimestamp.isEmpty()) {
            return false;
        }

        try {
            long ageSeconds = Duration.between(Instant.parse(creationTimestamp), Instant.now()).getSeconds();
            if (ageSeconds < minPodAgeSeconds) {
                LOG.info("Pod {} in namespace {} was created {}s ago (minimum age {}s), ignoring stale eviction request",
                        pod.getMetadata().getName(), pod.getMetadata().getNamespace(), ageSeconds, minPodAgeSeconds);
                return true;
            }
        } catch (DateTimeParseException e) {
            LOG.warn("Failed to parse creationTimestamp {} for Pod {} in namespace {}",
                    creationTimestamp, pod.getMetadata().getName(), pod.getMetadata().getNamespace(), e);
        }

        return false;
    }

    private boolean isAlreadyAnnotatedForRestart(Pod pod) {
        return pod.getMetadata() != null
                && pod.getMetadata().getAnnotations() != null
                && "true".equals(pod.getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"));
    }

    private AdmissionReview allowRequest(AdmissionRequest request) {
        return new AdmissionReviewBuilder()
                .withNewResponse()
                    .withUid(request.getUid())
                    .withAllowed(true)
                .endResponse()
                .build();
    }

    private AdmissionReview denyRequest(AdmissionRequest request) {
        return new AdmissionReviewBuilder()
                .withNewResponse()
                    .withUid(request.getUid())
                    .withAllowed(false)
                    .withStatus(new StatusBuilder().withCode(denyEvictionStatusCode).withMessage("The pod will be rolled by the Strimzi Cluster Operator").build())
                .endResponse()
                .build();
    }

    private AdmissionReview denyRecentlyCreatedPodRequest(AdmissionRequest request) {
        return new AdmissionReviewBuilder()
                .withNewResponse()
                    .withUid(request.getUid())
                    .withAllowed(false)
                    .withStatus(new StatusBuilder().withCode(404).withReason("NotFound").withMessage("The pod was recently created and should not be evicted").build())
                .endResponse()
                .build();
    }

    void annotatePodForRestart(Pod pod, boolean dryRun) {
        String name = pod.getMetadata().getName();
        String namespace = pod.getMetadata().getNamespace();
        if (pod.getMetadata() != null) {
            if (pod.getMetadata().getAnnotations() == null) {
                pod.getMetadata().setAnnotations(Map.of("strimzi.io/manual-rolling-update", "true"));
                LOG.info("Pod {} in namespace {} should be annotated for restart", name, namespace);
                patchPod(name, namespace, pod, dryRun);
            } else if (!"true".equals(pod.getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"))) {
                Map<String, String> newAnnos = new HashMap<>(pod.getMetadata().getAnnotations());
                newAnnos.put("strimzi.io/manual-rolling-update", "true");
                pod.getMetadata().setAnnotations(newAnnos);
                LOG.info("Pod {} in namespace {} should be annotated for restart", name, namespace);
                patchPod(name, namespace, pod, dryRun);
            } else {
                LOG.info("Pod {} in namespace {} is already annotated for restart", name, namespace);
            }

        } else {
            LOG.debug("Pod {} in namespace {} is not a Strimzi pod", name, namespace);
        }
    }


    void patchPod(String name, String namespace, Pod pod, boolean dryRun)   {
        if (!dryRun) {
            client.pods().inNamespace(namespace).withName(name).patch(pod);
            LOG.info("Pod {} in namespace {} was patched", name, namespace);
        } else {
            LOG.info("Pod {} in namespace {} was not patched because webhook is in dry-run mode", name, namespace);
        }
    }

    record EvictionRequest(String name, String namespace, String uid) {
    }
}
