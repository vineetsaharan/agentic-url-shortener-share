package io.github.vineetsaharan.agents.analysis;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The impact report is the boundary later steps are held to, so it must not change after it is built. */
class DefensiveCopyTest {

    @Test
    void anImpactReportCannotBeChangedByWhoeverBuiltItOrReadsIt() {
        List<String> scope = new ArrayList<>(List.of("scope: shortener-service/src/main/java/x/auth/"));
        List<String> endpoints = new ArrayList<>(List.of("POST /auth/login"));
        Map<String, List<String>> dependents = new LinkedHashMap<>();
        List<String> uses = new ArrayList<>(List.of("CurrentUser"));
        dependents.put("UrlController", uses);

        ImpactReport report = new ImpactReport("change", List.of(), List.of(), List.of(), List.of(), endpoints, List.of(), List.of(),
                dependents, List.of(), List.of(), List.of(), List.of(), scope);
        scope.add("scope: anything/else/");
        endpoints.clear();
        uses.add("Extra");
        dependents.put("Other", List.of("X"));

        assertThat(report.scope()).as("the boundary later steps are held to").containsExactly("scope: shortener-service/src/main/java/x/auth/");
        assertThat(report.endpoints()).containsExactly("POST /auth/login");
        assertThat(report.outsideDependents()).containsOnlyKeys("UrlController");
        assertThat(report.outsideDependents().get("UrlController")).containsExactly("CurrentUser");
        assertThatThrownBy(() -> report.scope().add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> report.outsideDependents().get("UrlController").add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> report.outsideDependents().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void whatWasLearnedAboutAClassKeepsItsOrderAndCannotBeChanged() {
        Set<String> methods = new LinkedHashSet<>(List.of("zeta", "alpha"));
        CodebaseModel.ClassInfo info = new CodebaseModel.ClassInfo("a.B", "B", "a", "a/B.java", false, Set.of("Entity"), Set.of(),
                List.of(), methods, Set.of(), null);

        methods.add("late");

        assertThat(info.methods()).containsExactly("zeta", "alpha");
        assertThat(info.isEntity()).isTrue();
        assertThatThrownBy(() -> info.methods().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aTableRecordAndAVaguenessReportAreCopies() {
        List<String> created = new ArrayList<>(List.of("V1"));
        CodebaseModel.TableInfo table = new CodebaseModel.TableInfo("users", created, List.of());
        created.add("V9");

        List<VaguenessAnalyzer.Finding> findings = new ArrayList<>(List.of(new VaguenessAnalyzer.Finding("TOO-SHORT", 10, "short")));
        VaguenessAnalyzer.Report report = new VaguenessAnalyzer.Report("make it better", 10, findings);
        findings.clear();

        assertThat(table.createdBy()).containsExactly("V1");
        assertThat(report.findings()).hasSize(1);
        assertThatThrownBy(() -> report.findings().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
}
