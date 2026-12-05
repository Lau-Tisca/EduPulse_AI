package com.edupulse.retrievalpre.acronym;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.DefaultResourceLoader;

class AcronymExpanderTest {

    // The real dictionary from src/main/resources/acronyms.yml.
    private final AcronymExpander expander =
            new AcronymExpander(new DefaultResourceLoader(), "classpath:acronyms.yml");

    // ---------- Success flows ----------

    @Test
    void loadsTheExternalYamlDictionary() {
        assertThat(expander.dictionary())
                .containsEntry("k8s", "Kubernetes")
                .containsEntry("rbac", "Role-Based Access Control")
                .containsKeys("cni", "pvc", "hpa", "crd", "oci", "tls");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "how does K8s HPA work            | how does K8s (Kubernetes) HPA (HorizontalPodAutoscaler) work",
            "configure RBAC                   | configure RBAC (Role-Based Access Control)",
            "k8s networking                   | k8s (Kubernetes) networking",
            "TLS, CNI and PVC                 | TLS (Transport Layer Security), CNI (Container Network Interface) and PVC (PersistentVolumeClaim)",
            "create a CRD.                    | create a CRD (CustomResourceDefinition).",
    })
    void expandsKnownAcronyms(String query, String expected) {
        assertThat(expander.expand(query)).isEqualTo(expected);
    }

    @Test
    void unknownWordsAreLeftUnchanged() {
        assertThat(expander.expand("what is a Deployment in GKE")).isEqualTo("what is a Deployment in GKE");
    }

    @Test
    void acronymsInsideOtherWordsAreNotExpanded() {
        // "TLSv1", "RBACRule", "K8sFoo" are not exactly an acronym.
        assertThat(expander.expand("TLSv1 RBACRule K8sFoo")).isEqualTo("TLSv1 RBACRule K8sFoo");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "list all PVCs           | list all PVCs (PersistentVolumeClaim)",
            "scan SBOMs for CVEs     | scan SBOMs (Software Bill of Materials) for CVEs (Common Vulnerabilities and Exposures)",
            "two HPAs                | two HPAs (HorizontalPodAutoscaler)",
    })
    void upperCasePluralsAreExpanded(String query, String expected) {
        assertThat(expander.expand(query)).isEqualTo(expected);
    }

    @Test
    void lowerCaseWordsEndingInSAreNotTreatedAsPlurals() {
        // "cas" is not "CA" + s, "pvs" is not written in capitals; "PVCS" is not a plural form.
        assertThat(expander.expand("cas pvs PVCS")).isEqualTo("cas pvs PVCS");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "enable MFA for IAM users        | enable MFA (Multi-Factor Authentication) for IAM (Identity and Access Management) users",
            "rotate KMS keys                 | rotate KMS (Key Management Service) keys",
            "SAST vs DAST in CI              | SAST (Static Application Security Testing) vs DAST (Dynamic Application Security Testing) in CI (Continuous Integration)",
            "mTLS between pods               | mTLS (mutual TLS) between pods",
            "CSI driver for a PV             | CSI (Container Storage Interface) driver for a PV (PersistentVolume)",
            "RTO and RPO targets             | RTO (Recovery Time Objective) and RPO (Recovery Point Objective) targets",
    })
    void expandsCorpusAcronymsAddedInWeek3(String query, String expected) {
        assertThat(expander.expand(query)).isEqualTo(expected);
    }

    @Test
    void cdIsDeliberatelyNotInTheDictionary() {
        // "CD" would also match the shell command `cd`.
        assertThat(expander.dictionary()).doesNotContainKey("cd");
        assertThat(expander.expand("cd /tmp and run kubectl")).isEqualTo("cd /tmp and run kubectl");
    }

    @Test
    void sameAcronymIsExpandedOnlyOnce() {
        assertThat(expander.expand("K8s vs K8s")).isEqualTo("K8s (Kubernetes) vs K8s");
    }

    @Test
    void longFormAlreadyPresentIsNotRepeated() {
        assertThat(expander.expand("Kubernetes K8s pods")).isEqualTo("Kubernetes K8s pods");
    }

    @Test
    void expansionIsIdempotent() {
        String once = expander.expand("K8s RBAC with TLS");
        assertThat(expander.expand(once)).isEqualTo(once);
    }

    // ---------- Failure / edge flows ----------

    @Test
    void nullAndBlankQueriesAreReturnedAsIs() {
        assertThat(expander.expand(null)).isNull();
        assertThat(expander.expand("  ")).isEqualTo("  ");
    }

    @Test
    void missingDictionaryFileFailsAtStartup() {
        assertThatThrownBy(() -> new AcronymExpander(new DefaultResourceLoader(), "classpath:missing.yml"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void fileWithoutAcronymsMapFailsAtStartup() {
        // application.yml exists but has no top-level "acronyms:" map.
        assertThatThrownBy(() -> new AcronymExpander(new DefaultResourceLoader(), "classpath:application.yml"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("acronyms");
    }

    @Test
    void invalidEntriesAreSkipped() {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("K8s", "Kubernetes");
        entries.put("NOT VALID", "two words");
        entries.put("EMPTY", " ");
        AcronymExpander custom = new AcronymExpander(entries);

        assertThat(custom.dictionary()).containsOnlyKeys("k8s");
    }

    @Test
    void adversarialInputIsFast() {
        String input = "K8s ".repeat(250) + "a".repeat(5000) + "!";
        long start = System.nanoTime();
        expander.expand(input);
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(50);
    }
}
