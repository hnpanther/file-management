package com.hnp.filemanagement.ims.lists;

import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentListService;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentListService.Filter;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentOrder;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.util.function.LongSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The IMS lists over 50,000 documents, 20,000 CAPA cases and 500 audit programmes (roadmap 8.24), for an
 * administrator and for a reader of six units of forty. Measured 2026-12-23, read whole and cut in Java before:
 * a page of documents 760-980 ms, by title 800-1,480, a search 710-800, the library 640, CAPA 340-380, the dashboard
 * 2,070-2,600; now 17-72 ms each, the dashboard's figures 62. The bound is generous - a shared database in a container, not a benchmark.
 */
@ServiceIntegrationTest
@Import(ImsListData.class)
@Tag("scale")
class ImsListScaleTest extends DatabaseSupport {

    static final long BOUND_MS = 400;

    @Autowired private ImsListData data;
    @Autowired private ImsDocumentListService documents;
    @Autowired private ImsCapaService capa;
    @Autowired private ImsAuditService audits;
    @Autowired private EntityManager entityManager;

    @Test
    @DisplayName("Every list and the dashboard's figures answer within bounds over tens of thousands of records")
    void atScale() {
        var world = data.create(50_000, 20_000, 500);
        for (int reader : new int[]{world.admin(), world.unitReader()}) {
            System.out.println("READER " + (reader == world.admin() ? "administrator" : "of six units"));
            Filter search = new Filter("کمپرسور 77", null, null, null);
            time("documents page", () -> documents.page(reader, Filter.NONE, ImsDocumentOrder.NEWEST, 1, 15).slice().totalItems());
            time("documents page 300", () -> documents.page(reader, Filter.NONE, ImsDocumentOrder.NEWEST, 300, 15).slice().totalItems());
            time("documents search", () -> documents.page(reader, search, ImsDocumentOrder.NEWEST, 1, 15).slice().totalItems());
            time("documents by title", () -> documents.page(reader, Filter.NONE, ImsDocumentOrder.TITLE, 1, 15).slice().totalItems());
            time("approved page", () -> documents.approvedPage(reader, Filter.NONE, ImsDocumentOrder.NEWEST, 1, 15).totalItems());
            time("approved search", () -> documents.approvedPage(reader, new Filter("کمپرسور", null, null, null), ImsDocumentOrder.NEWEST, 1, 15).totalItems());
            time("capa page", () -> capa.page(reader, ImsCapaService.Filter.NONE, 1, 15).slice().totalItems());
            time("capa overdue", () -> capa.page(reader, new ImsCapaService.Filter(null, ImsCapaService.View.OVERDUE, null), 1, 15).slice().totalItems());
            time("programmes page", () -> audits.programmes(reader, null, 1, 15).totalItems());
            time("dashboard figures", () -> documents.counts(reader, Filter.NONE).all() + audits.countProgrammes(reader)
                    + capa.page(reader, ImsCapaService.Filter.NONE, 1, 5).slice().totalItems());
        }
    }

    private void time(String what, LongSupplier work) {
        long best = Long.MAX_VALUE;
        long rows = 0;
        for (int i = 0; i < 3; i++) {
            entityManager.clear();
            long started = System.nanoTime();
            rows = work.getAsLong();
            best = Math.min(best, (System.nanoTime() - started) / 1_000_000);
        }
        System.out.printf("SCALE %-20s %6d ms  %d rows%n", what, best, rows);
        assertThat(rows).as(what).isPositive();
        assertThat(best).as(what).isLessThan(BOUND_MS);
    }
}
