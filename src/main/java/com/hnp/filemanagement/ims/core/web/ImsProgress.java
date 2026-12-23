package com.hnp.filemanagement.ims.core.web;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Where a record stands on its way, for the row of steps its page shows ({@code @imsProgress}): each kind's stages in
 * order, a stage being the states it covers. A step's text is {@code ims.progress.<kind>.<number>}.
 */
@Component("imsProgress")
public class ImsProgress {

    /** @param mark {@code done}, {@code current} or {@code next} */
    public record Step(String message, String mark) {}

    private static final Map<String, List<List<String>>> STAGES = Map.of(
            "REVISION", List.of(List.of("DRAFT", "RETURNED"), List.of("PENDING_IMS_CHECK"), List.of("IN_REVIEW"),
                    List.of("APPROVED"), List.of("EFFECTIVE", "SUPERSEDED", "OBSOLETE")),
            "CAPA", List.of(List.of("DRAFT", "SUBMITTED"), List.of("UNDER_REVIEW", "DEFERRED"),
                    List.of("ACTION_REQUIRED", "IN_PROGRESS", "REOPENED"), List.of("PENDING_VERIFICATION"),
                    List.of("PENDING_EFFECTIVENESS"), List.of("CLOSED", "NO_ACTION_REQUIRED")),
            "PROGRAMME", List.of(List.of("DRAFT"), List.of("SUBMITTED"), List.of("APPROVED"), List.of("IN_PROGRESS"),
                    List.of("COMPLETED")),
            "SESSION", List.of(List.of("PLANNED"), List.of("IN_PROGRESS"), List.of("REVIEW_PENDING"),
                    List.of("REPORT_APPROVED"), List.of("COMPLETED")));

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
            steps.add(new Step("ims.progress." + kind + "." + (i + 1), done ? "done" : i == at ? "current" : "next"));
        }
        return steps;
    }
}
