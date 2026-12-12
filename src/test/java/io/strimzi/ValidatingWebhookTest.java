/*
 * Copyright Strimzi authors.
 * License: Apache License 2.0 (see the file LICENSE or http://apache.org/licenses/LICENSE-2.0.html).
 */
package io.strimzi;

import io.fabric8.kubernetes.api.model.DeleteOptionsBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.api.model.PreconditionsBuilder;
import io.fabric8.kubernetes.api.model.admission.v1.AdmissionRequest;
import io.fabric8.kubernetes.api.model.admission.v1.AdmissionReview;
import io.fabric8.kubernetes.api.model.admission.v1.AdmissionReviewBuilder;
import io.fabric8.kubernetes.api.model.policy.v1.Eviction;
import io.fabric8.kubernetes.api.model.policy.v1.EvictionBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.PodResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import static org.mockito.Mockito.when;

@SuppressWarnings({"checkstyle:ClassDataAbstractionCoupling"})
public class ValidatingWebhookTest {
    KubernetesClient client;
    MixedOperation<Pod, PodList, PodResource> pods;
    NonNamespaceOperation<Pod, PodList, PodResource> inNamespace;
    PodResource podResource;

    @SuppressWarnings("unchecked")
    @BeforeEach
    public void setup() {
        client = mock(KubernetesClient.class);
        pods = mock(MixedOperation.class);
        inNamespace = mock(NonNamespaceOperation.class);
        podResource = mock(PodResource.class);

        when(inNamespace.withName(any())).thenReturn(podResource);
        when(pods.inNamespace(eq("my-namespace"))).thenReturn(inNamespace);
        when(client.pods()).thenReturn(pods);
    }

    @Test
    public void testEvictionAllowed() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, false);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionDenied() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionDeniedWithCustomStatusCode() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true, 429);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(429));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionCorrectUid() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels, "POD-UID"));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionWrongUid() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod pod = new PodBuilder(mockedPod(false, labels))
                .editMetadata()
                    .withUid("ANOTHER-POD-UUID")
                .endMetadata()
                .build();
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(pod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels, "WRONG-UID"));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testV1Beta1Eviction() {
        String podName = "my-cluster-kafka-1";
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        AdmissionRequest admissionRequest = new AdmissionRequest();
        admissionRequest.setObject(new io.fabric8.kubernetes.api.model.policy.v1beta1.EvictionBuilder()
                .withNewMetadata()
                    .withName(podName)
                    .withNamespace("my-namespace")
                .endMetadata()
                .build());
        admissionRequest.setDryRun(false);
        admissionRequest.setUid("SOME-UUID");

        AdmissionReview admissionReview =  new AdmissionReviewBuilder()
                .withRequest(admissionRequest)
                .build();

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(admissionReview);

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionOnPodWithoutAnnotations() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod mockedPod = mockedPod(false, labels);
        mockedPod.getMetadata().setAnnotations(null);

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().size(), is(1));
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionOnPodWithExistingAnnotations() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod mockedPod = mockedPod(false, labels);
        mockedPod.getMetadata().setAnnotations(Map.of("someAnno1", "someValue1", "someAnno2", "someValue2"));

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().size(), is(3));
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("someAnno1"), is("someValue1"));
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("someAnno2"), is("someValue2"));
    }

    @Test
    public void testEmptyLabel() {
        final Map<String, String> labels = Collections.emptyMap();

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testNullLabel() {
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, null));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, null));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testCorrectLabelWrongValue() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-foo"
        );

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testCorrectLabelCorrectKafkaValue() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testDryRun() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        when(podResource.get()).thenReturn(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(true, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testNoKindLabel() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testPodDoesNotExist() {
        when(podResource.get()).thenReturn(null);
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testAlreadyHasRuLabel() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(true, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testEvictionWithoutNamespace() {
        String podName = "my-cluster-kafka-1";
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        AdmissionRequest admissionRequest = new AdmissionRequest();
        admissionRequest.setObject(new EvictionBuilder()
                .withNewMetadata()
                .withName(podName)
                .endMetadata()
                .build());
        admissionRequest.setDryRun(false);
        admissionRequest.setNamespace("my-namespace");
        admissionRequest.setUid("SOME-UUID");

        AdmissionReview request =  new AdmissionReviewBuilder()
                .withRequest(admissionRequest)
                .build();

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(request);

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testNoNamespaceAnywhere() {
        String podName = "my-cluster-kafka-1";
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        AdmissionRequest admissionRequest = new AdmissionRequest();
        admissionRequest.setObject(new EvictionBuilder()
                .withNewMetadata()
                    .withName(podName)
                .endMetadata()
                .build());
        admissionRequest.setDryRun(false);
        admissionRequest.setUid("SOME-UUID");

        AdmissionReview request =  new AdmissionReviewBuilder()
                .withRequest(admissionRequest)
                .build();

        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(true, labels));

        ValidatingWebhook webhook = new ValidatingWebhook(client, true);
        AdmissionReview reviewResponse = webhook.webhook(request);

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, never()).get();
        verify(podResource, never()).patch((Pod) any());
    }

    private Pod mockedPod(boolean ruAnno, Map<String, String> labels) {
        String podName = "my-cluster-kafka-1";
        Pod pod = new PodBuilder()
                .withNewMetadata()
                    .withName(podName)
                    .withLabels(labels)
                    .withNamespace("my-namespace")
                    .withAnnotations(Collections.emptyMap())
                    .withUid("POD-UID")
                .endMetadata()
                .withNewSpec()
                .endSpec()
                .build();

        if (ruAnno)  {
            pod.getMetadata().getAnnotations().put("strimzi.io/manual-rolling-update", "true");
        }

        return pod;
    }

    private AdmissionReview reviewRequest(boolean dryRun, Map<String, String> labels, String preconditionsUid)   {
        Eviction eviction = new EvictionBuilder()
                .withNewMetadata()
                    .withName("my-cluster-kafka-1")
                    .withNamespace("my-namespace")
                    .withLabels(labels)
                .endMetadata()
                .build();

        if (preconditionsUid != null)   {
            eviction.setDeleteOptions(new DeleteOptionsBuilder().withPreconditions(new PreconditionsBuilder().withUid(preconditionsUid).build()).build());
        }

        AdmissionRequest admissionRequest = new AdmissionRequest();
        admissionRequest.setObject(eviction);
        admissionRequest.setDryRun(dryRun);
        admissionRequest.setUid("SOME-UUID");

        return new AdmissionReviewBuilder()
                .withRequest(admissionRequest)
                .build();
    }

    private AdmissionReview reviewRequest(boolean dryRun, Map<String, String> labels)   {
        return reviewRequest(dryRun, labels, null);
    }

    @Test
    public void testNamespaceFilteringEmptyDrainNamespaces() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        // Empty drainNamespaces should watch all namespaces
        ValidatingWebhook webhook = new ValidatingWebhook(client, true, "");
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testNamespaceFilteringWithWatchedNamespace() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        // my-namespace is in the drain namespaces list
        ValidatingWebhook webhook = new ValidatingWebhook(client, true, "my-namespace,other-namespace");
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testNamespaceFilteringWithUnwatchedNamespace() {
        // Set up different namespace than "my-namespace"
        NonNamespaceOperation<Pod, PodList, PodResource> unwatchedInNamespace = mock(NonNamespaceOperation.class);
        PodResource unwatchedPodResource = mock(PodResource.class);
        when(unwatchedInNamespace.withName(any())).thenReturn(unwatchedPodResource);
        when(pods.inNamespace(eq("unwatched-namespace"))).thenReturn(unwatchedInNamespace);
        
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        
        // Create request for unwatched namespace
        Eviction eviction = new EvictionBuilder()
                .withNewMetadata()
                    .withName("my-cluster-kafka-1")
                    .withNamespace("unwatched-namespace")
                    .withLabels(labels)
                .endMetadata()
                .build();

        AdmissionRequest admissionRequest = new AdmissionRequest();
        admissionRequest.setObject(eviction);
        admissionRequest.setDryRun(false);
        admissionRequest.setUid("SOME-UUID");

        AdmissionReview request = new AdmissionReviewBuilder()
                .withRequest(admissionRequest)
                .build();

        // unwatched-namespace is not in the drain namespaces list
        ValidatingWebhook webhook = new ValidatingWebhook(client, true, "my-namespace,other-namespace");
        AdmissionReview reviewResponse = webhook.webhook(request);

        // Should allow the eviction since namespace is not watched
        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        // Should not even try to get the pod since namespace is filtered out
        verify(unwatchedPodResource, never()).get();
        verify(unwatchedPodResource, never()).patch((Pod) any());
    }

    @Test
    public void testNamespaceFilteringWithSpacesInList() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        // Test with spaces around namespace names
        ValidatingWebhook webhook = new ValidatingWebhook(client, true, " my-namespace , other-namespace ");
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testNamespaceFilteringWithWildcard() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(mockedPod(false, labels));

        // "*" should watch all namespaces (same as empty string)
        ValidatingWebhook webhook = new ValidatingWebhook(client, true, "*");
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(500));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    private ArgumentCaptor<Pod> stubPodGetAndPatch(Pod currentPod) {
        ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
        when(podResource.get()).thenReturn(currentPod);
        when(podResource.patch(podCaptor.capture())).thenReturn(new Pod());
        return podCaptor;
    }

    @Test
    public void testEvictionDeniedOnRecentlyCreatedPod() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod recentPod = new PodBuilder(mockedPod(false, labels))
                .editMetadata()
                    .withCreationTimestamp(Instant.now().minusSeconds(5).toString())
                .endMetadata()
                .build();
        when(podResource.get()).thenReturn(recentPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true, 429, 30);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(404));
        assertThat(reviewResponse.getResponse().getStatus().getReason(), is("NotFound"));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod was recently created and should not be evicted"));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testEvictionOnOlderPod() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod olderPod = new PodBuilder(mockedPod(false, labels))
                .editMetadata()
                    .withCreationTimestamp(Instant.now().minusSeconds(120).toString())
                .endMetadata()
                .build();
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(olderPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true, 429, 30);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(429));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionOnRecentlyCreatedPodWithMatchingUid() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod recentPod = new PodBuilder(mockedPod(false, labels))
                .editMetadata()
                    .withCreationTimestamp(Instant.now().minusSeconds(5).toString())
                .endMetadata()
                .build();
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(recentPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true, 429, 30);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels, "POD-UID"));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(429));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionOnRecentlyCreatedPodWhenMinAgeDisabled() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod recentPod = new PodBuilder(mockedPod(false, labels))
                .editMetadata()
                    .withCreationTimestamp(Instant.now().minusSeconds(5).toString())
                .endMetadata()
                .build();
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(recentPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true, 429);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(429));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }

    @Test
    public void testEvictionOnRecentlyCreatedAlreadyAnnotatedPod() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod recentPod = new PodBuilder(mockedPod(true, labels))
                .editMetadata()
                    .withCreationTimestamp(Instant.now().minusSeconds(5).toString())
                .endMetadata()
                .build();
        when(podResource.get()).thenReturn(recentPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, true, 429, 30);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(false));
        assertThat(reviewResponse.getResponse().getStatus().getCode(), is(429));
        assertThat(reviewResponse.getResponse().getStatus().getMessage(), is("The pod will be rolled by the Strimzi Cluster Operator"));
        verify(podResource, times(1)).get();
        verify(podResource, never()).patch((Pod) any());
    }

    @Test
    public void testEvictionOnRecentlyCreatedPodWhenAllowingEviction() {
        final Map<String, String> labels = Map.of(
                "strimzi.io/kind", "Kafka",
                "strimzi.io/name", "my-cluster-kafka"
        );
        Pod recentPod = new PodBuilder(mockedPod(false, labels))
                .editMetadata()
                    .withCreationTimestamp(Instant.now().minusSeconds(5).toString())
                .endMetadata()
                .build();
        ArgumentCaptor<Pod> podCaptor = stubPodGetAndPatch(recentPod);

        ValidatingWebhook webhook = new ValidatingWebhook(client, false, 429, 30);
        AdmissionReview reviewResponse = webhook.webhook(reviewRequest(false, labels));

        assertThat(reviewResponse.getResponse().getUid(), is("SOME-UUID"));
        assertThat(reviewResponse.getResponse().getAllowed(), is(true));
        verify(podResource, times(1)).get();
        verify(podResource, times(1)).patch((Pod) any());
        assertThat(podCaptor.getValue().getMetadata().getAnnotations().get("strimzi.io/manual-rolling-update"), is("true"));
    }
}
