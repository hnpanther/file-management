package com.hnp.filemanagement.doccontrol.core.web;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Where a record stands on its way, for the row of steps its page shows ({@code @dcProgress}): each kind's stages in
 * order, a stage being the states it covers. A step's text is {@code docControl.progress.<kind>.<number>}.
 */
@Component("dcProgress")
public class DocControlProgress {

    /** @param mark {@code done}, {@code current} or {@code next} */
    public record Step(String message, String mark) {}

    private static final Map<String, List<List<String>>> STAGES = Map.of(
            "REVISION", List.of(List.of("DRAFT", "RETURNED"), List.of("PENDING_CONTROL_CHECK"), List.of("IN_REVIEW"),
                    List.of("APPROVED"), List.of("EFFECTIVE", "SUPERSEDED", "OBSOLETE")));

    /** The steps of a record in this state; none where its way was broken off (cancelled). */
    public List<Step> of(String kind, String status) {
        List<List<String>> stages = STAGES.get(kind);
        int at = 0;
        while (at < stages.size() && !stages.get(at).contains(status)) {
            at++;
        }
        if (at == stages.size()) {
            return List.of();
        }
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < stages.size(); i++) {
            // The last stage is an end, not something being waited for.
            boolean done = i < at || at == stages.size() - 1;
            steps.add(new Step("docControl.progress." + kind + "." + (i + 1), done ? "done" : i == at ? "current" : "next"));
        }
        return steps;
    }
}
