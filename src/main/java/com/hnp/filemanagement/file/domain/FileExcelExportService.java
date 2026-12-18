package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.file.persistence.FileDownloadQuery;
import com.hnp.filemanagement.file.persistence.FileHistoryQuery;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.PageResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Generates RTL Excel ({@code .xlsx}) exports for DMS file lists, file history, and download logs
 * while strictly applying the caller's folder read scope.
 */
@Service
@Transactional(readOnly = true)
public class FileExcelExportService {

    private static final int MAX_EXPORT_ROWS = 5_000;

    private final FileService fileService;
    private final FileHistoryService fileHistoryService;
    private final FileDownloadService fileDownloadService;
    private final JalaliDate jalaliDate;

    public FileExcelExportService(FileService fileService,
                                  FileHistoryService fileHistoryService,
                                  FileDownloadService fileDownloadService,
                                  JalaliDate jalaliDate) {
        this.fileService = fileService;
        this.fileHistoryService = fileHistoryService;
        this.fileDownloadService = fileDownloadService;
        this.jalaliDate = jalaliDate;
    }

    public byte[] exportFileList(String search, int principalId) {
        PageResponse<FileInfoDTO> page = fileService.getPageFileInfo(MAX_EXPORT_ROWS, 0, search, principalId);
        List<String> headers = List.of("شناسه", "نام فایل", "پوشه", "آخرین نسخه", "وضعیت انتشار", "ایجادکننده", "تاریخ ایجاد", "توضیحات");
        List<List<String>> rows = page.content().stream().map(f -> List.of(
                f.getId() != null ? String.valueOf(f.getId()) : "",
                nvl(f.getFileName()),
                nvl(f.getFolderTitle()),
                f.getLastVersion() != null ? "v" + f.getLastVersion() : "",
                Integer.valueOf(0).equals(f.getState()) ? "عمومی" : "خصوصی",
                nvl(f.getCreatedBy()),
                f.getCreatedAt() != null ? jalaliDate.format(f.getCreatedAt()) : "",
                nvl(f.getDescription())
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("فهرست فایل‌ها", headers, rows);
    }

    public byte[] exportFileHistory(FileHistoryQuery query, int principalId) {
        var page = fileHistoryService.search(query, 0, MAX_EXPORT_ROWS, principalId);
        List<String> headers = List.of("زمان", "رویداد", "نام فایل", "نسخه", "پسوند", "پوشه", "کاربر", "کلید API", "توضیحات");
        List<List<String>> rows = page.entries().stream().map(e -> List.of(
                e.occurredAt() != null ? jalaliDate.format(e.occurredAt()) : "",
                e.event() != null ? e.event().name() : "",
                nvl(e.fileName()),
                e.version() != null ? "v" + e.version() : "",
                nvl(e.fileExtension()),
                nvl(e.folderTitle()),
                nvl(e.username()),
                nvl(e.apiKeyTitle()),
                nvl(e.detail())
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("تاریخچه فایل‌ها", headers, rows);
    }

    public byte[] exportDownloads(FileDownloadQuery query, int principalId) {
        var page = fileDownloadService.search(query, 0, MAX_EXPORT_ROWS, principalId);
        List<String> headers = List.of("زمان", "کانال", "نام فایل", "نسخه", "کاربر", "کلید API", "آدرس IP");
        List<List<String>> rows = page.entries().stream().map(e -> List.of(
                e.occurredAt() != null ? jalaliDate.format(e.occurredAt()) : "",
                e.channel() != null ? e.channel().name() : "",
                nvl(e.fileName()),
                e.version() != null ? "v" + e.version() : "",
                nvl(e.username()),
                nvl(e.apiKeyTitle()),
                nvl(e.clientIp())
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("گزارش دانلودها", headers, rows);
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
