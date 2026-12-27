package com.hnp.filemanagement.webhook;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.security.RequestAuthority;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.util.JalaliDate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Manages folder-to-webhook file push rules and per-file JSON responses (roadmap 13.20).
 *
 * <p>Works for any file type (Excel, PDF, Word, images, archives, etc.): when a file or new
 * version is uploaded into a watched folder, this service queues a {@link FileWebhookResponse}
 * row and dispatches the file bytes asynchronously after the upload transaction commits.
 */
@Service
@Transactional(readOnly = true)
public class FolderWebhookService {

    public record RuleView(int id, String externalId, String name, int folderId, String folderLabel,
                           boolean includeSubfolders, String url, boolean hasSigningSecret,
                           String authHeaderName, boolean hasAuthHeader, int timeoutSeconds,
                           boolean enabled, String createdByUsername, Instant createdAt, String extensions,
                           FolderWebhookRule.UploadKind uploadKind, WebhookConditions conditions) {
    }

    public record ResponseView(int id, String externalId, int ruleId, String ruleName,
                               int fileInfoId, int fileDetailsId, String fileName, int version,
                               String status, Integer httpStatus, String responseJson,
                               String errorMessage, String requestedByUsername,
                               Instant sentAt, Instant completedAt, Instant createdAt) {

        ResponseView withoutError() {
            return new ResponseView(id, externalId, ruleId, ruleName, fileInfoId, fileDetailsId, fileName, version, status,
                    httpStatus, null, null, requestedByUsername, sentAt, completedAt, createdAt);
        }
    }

    private final WebhookFilters filters;
    private final FolderWebhookRuleRepository ruleRepository;
    private final FileWebhookResponseRepository responseRepository;
    private final FolderRepository folderRepository;
    private final FileInfoRepository fileInfoRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final UserRepository userRepository;
    private final FolderAccessService folderAccessService;
    private final ActionHistoryService actionHistoryService;
    private final WebhookProperties webhookProperties;
    private final WebhookSecrets secrets;
    private final FolderWebhookDispatcher dispatcher;
    private final JalaliDate jalaliDate;
    private final Clock clock;

    public FolderWebhookService(WebhookFilters filters, FolderWebhookRuleRepository ruleRepository,
                                FileWebhookResponseRepository responseRepository,
                                FolderRepository folderRepository,
                                FileInfoRepository fileInfoRepository,
                                FileDetailsRepository fileDetailsRepository,
                                UserRepository userRepository,
                                FolderAccessService folderAccessService,
                                ActionHistoryService actionHistoryService,
                                WebhookProperties webhookProperties,
                                WebhookSecrets secrets,
                                FolderWebhookDispatcher dispatcher,
                                JalaliDate jalaliDate,
                                Clock clock) {
        this.filters = filters;
        this.ruleRepository = ruleRepository;
        this.responseRepository = responseRepository;
        this.folderRepository = folderRepository;
        this.fileInfoRepository = fileInfoRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.userRepository = userRepository;
        this.folderAccessService = folderAccessService;
        this.actionHistoryService = actionHistoryService;
        this.webhookProperties = webhookProperties;
        this.secrets = secrets;
        this.dispatcher = dispatcher;
        this.jalaliDate = jalaliDate;
        this.clock = clock;
    }

    /** The rules on the folders this person may read: a rule names its folder and where its files go (issue 157). */
    public List<RuleView> listRules(int principalId) {
        var access = folderAccessService.accessFor(principalId);
        return ruleRepository.findAllWithFolderAndCreator().stream()
                .filter(rule -> access.canRead(rule.getFolder().getPath()))
                .map(FolderWebhookService::toRuleView)
                .toList();
    }

    /**
     * What the receivers answered for this file. An answer that succeeded is for the file's readers - that is what it is
     * asked for; what a failure said (an inner address, a receiver's error page) is for those who look after the rules.
     */
    public List<ResponseView> listResponsesForFile(int fileInfoId) {
        boolean administers = RequestAuthority.holdsAny(PermissionEnum.WEBHOOKS_PAGE, PermissionEnum.SAVE_WEBHOOK);
        return responseRepository.findByFileInfoIdWithDetails(fileInfoId).stream()
                .map(FolderWebhookService::toResponseView)
                .map(view -> administers || !"FAILED".equals(view.status()) ? view : view.withoutError())
                .toList();
    }

    public List<ResponseView> listResponsesForFileAuthorized(int fileInfoId, int principalId) {
        FileInfo fileInfo = fileInfoRepository.findById(fileInfoId)
                .orElseThrow(() -> new ResourceNotFoundException("file not found: id=" + fileInfoId));
        folderAccessService.requireReadAccess(folderAccessService.accessFor(principalId), fileInfo);
        return listResponsesForFile(fileInfoId);
    }

    @Transactional
    public RuleView createRule(String name, Integer folderId, boolean includeSubfolders,
                               String url, String signingSecret, String authHeaderName,
                               String authHeaderValue, Integer timeoutSeconds, int principalId) {
        return createRule(name, folderId, includeSubfolders, url, signingSecret, authHeaderName, authHeaderValue,
                timeoutSeconds, principalId, "", FolderWebhookRule.UploadKind.ALL, WebhookConditions.ANY);
    }

    @Transactional
    public RuleView createRule(String name, Integer folderId, boolean includeSubfolders,
                               String url, String signingSecret, String authHeaderName,
                               String authHeaderValue, Integer timeoutSeconds, int principalId,
                               String extensions, FolderWebhookRule.UploadKind uploadKind, WebhookConditions conditions) {
        String cleanName = name == null ? "" : name.strip();
        if (cleanName.isBlank() || cleanName.length() > 120) {
            throw new InvalidDataException("rule name is required (1..120 chars)", "folderWebhook.error.nameRequired");
        }
        if (folderId == null) {
            throw new InvalidDataException("folderId is required", "folderWebhook.error.folderRequired");
        }
        Folder folder = folderRepository.findById(folderId)
                .filter(f -> f.getKind() != FolderKind.ROOT && f.getPath() != null && !f.getPath().startsWith("/0/"))
                .orElseThrow(() -> new InvalidDataException("folder not found or invalid", "folderWebhook.error.folderNotFound"));

        // A rule sends the files' bytes out, so whoever makes one could have read them. Said as a folder that is not
        // there: a refusal would name one the person may not know of.
        if (!folderAccessService.accessFor(principalId).canRead(folder.getPath())) {
            throw new InvalidDataException("folder not readable, id=" + folderId, "folderWebhook.error.folderNotFound");
        }

        String cleanUrl = url == null ? "" : url.strip();
        URI parsed;
        try {
            parsed = URI.create(cleanUrl);
        } catch (IllegalArgumentException e) {
            throw new InvalidDataException("invalid webhook url", "folderWebhook.error.invalidUrl");
        }
        if (!FolderWebhookDispatcher.isUrlPermitted(parsed, webhookProperties.allowedHosts())) {
            throw new InvalidDataException("webhook url not permitted", "folderWebhook.error.invalidUrl");
        }

        Instant now = Instant.now(clock);
        FolderWebhookRule rule = new FolderWebhookRule();
        rule.setExternalId(UUID.randomUUID().toString());
        rule.setName(cleanName);
        rule.setConditions(filters.validate(conditions));
        rule.setUploadKind(uploadKind);
        rule.setExtensions(WebhookService.requireExtensions(extensions));
        rule.setFolder(folder);
        rule.setIncludeSubfolders(includeSubfolders);
        rule.setUrl(cleanUrl);
        if (authHeaderName != null && !authHeaderName.isBlank()) {
            WebhookService.requireHeaderName(authHeaderName.strip());
        }
        if ((authHeaderName == null || authHeaderName.isBlank()) != (authHeaderValue == null || authHeaderValue.isBlank())
                || (authHeaderValue != null && authHeaderValue.chars().anyMatch(Character::isISOControl))) {
            throw new InvalidDataException("invalid header value", "webhook.invalid.authName");
        }
        rule.setAuthHeaderName(blankToNull(authHeaderName, 200));
        String signing = secretOf(signingSecret, 300);
        String authValue = secretOf(authHeaderValue, 1000);
        if ((signing != null || authValue != null) && !secrets.configured()) {
            throw new InvalidDataException("no master key", "webhook.invalid.noMasterKey");
        }
        rule.setTimeoutSeconds(timeoutSeconds == null ? 30 : Math.clamp(timeoutSeconds, 5, 120));
        rule.setEnabled(true);
        rule.setCreatedBy(userRepository.getReferenceById(principalId));
        rule.setCreatedAt(now);
        rule.setUpdatedAt(now);
        ruleRepository.save(rule);
        // Sealed for this rule, so only once it has its id.
        rule.setSigningSecret(signing == null ? null : secrets.sealFolderSigning(rule.getId(), signing));
        rule.setAuthHeaderValue(authValue == null ? null : secrets.sealFolderAuth(rule.getId(), authValue));

        actionHistoryService.saveActionHistory(EntityEnum.FolderWebhookRule, rule.getId(), ActionEnum.CREATE,
                principalId, "CREATE_FOLDER_WEBHOOK_RULE",
                "name=" + cleanName + ", folderId=" + folderId + ", includeSubfolders=" + includeSubfolders);

        return toRuleView(rule);
    }

    /** The rule, of a folder this person may read; any other is not there, as {@link #createRule} says of its folder. */
    private FolderWebhookRule requireRule(int ruleId, int principalId) {
        return ruleRepository.findById(ruleId)
                .filter(rule -> folderAccessService.accessFor(principalId).canRead(rule.getFolder().getPath()))
                .orElseThrow(() -> new ResourceNotFoundException("folder webhook rule not found: id=" + ruleId));
    }

    @Transactional
    public void toggleRuleEnabled(int ruleId, int principalId) {
        FolderWebhookRule rule = requireRule(ruleId, principalId);
        rule.setEnabled(!rule.isEnabled());
        rule.setUpdatedAt(Instant.now(clock));
        actionHistoryService.saveActionHistory(EntityEnum.FolderWebhookRule, rule.getId(),
                ActionEnum.UPDATE_CHANGE_STATE, principalId,
                "TOGGLE_FOLDER_WEBHOOK_RULE", "enabled=" + rule.isEnabled());
    }

    @Transactional
    public void deleteRule(int ruleId, int principalId) {
        FolderWebhookRule rule = requireRule(ruleId, principalId);
        String name = rule.getName();
        ruleRepository.delete(rule);
        actionHistoryService.saveActionHistory(EntityEnum.FolderWebhookRule, ruleId, ActionEnum.DELETE,
                principalId, "DELETE_FOLDER_WEBHOOK_RULE", "name=" + name);
    }

    /**
     * Called inside the upload transaction after a new file or revision has been stored.
     * Enqueues a {@link FileWebhookResponse} row for each matching active folder rule and triggers
     * asynchronous HTTP dispatch strictly after the transaction commits.
     */
    @Transactional
    public List<Integer> triggerForUploadedRevision(FileInfo fileInfo, FileDetails fileDetails, int principalId, boolean newFile) {
        Folder folder = fileInfo.getFolder();
        if (folder == null || folder.getPath() == null || folder.getPath().startsWith("/0/")) {
            return List.of();
        }
        List<FolderWebhookRule> rules = ruleRepository.findMatchingActiveRules(folder.getId(), folder.getPath());
        if (rules.isEmpty()) {
            return List.of();
        }
        Instant now = Instant.now(clock);
        List<Integer> createdIds = new ArrayList<>(rules.size());
        var actor = filters.actor(principalId);
        var kind = newFile ? FolderWebhookRule.UploadKind.NEW_FILE : FolderWebhookRule.UploadKind.NEW_REVISION;
        for (FolderWebhookRule rule : rules) {
            if (rule.getUploadKind() != FolderWebhookRule.UploadKind.ALL && rule.getUploadKind() != kind) continue;
            var extensions = WebhookRules.extensions(rule.getExtensions());
            if (!extensions.isEmpty() && !extensions.contains(fileDetails.getFileExtension().toLowerCase(java.util.Locale.ROOT))) continue;
            var conditions = WebhookConditions.orAny(rule.getConditions());
            if (!conditions.acceptsSize(fileDetails.getFileSize()) || !conditions.acceptsActor(actor)) continue;
            FileWebhookResponse row = new FileWebhookResponse();
            row.setExternalId(UUID.randomUUID().toString());
            row.setRule(rule);
            row.setFileInfo(fileInfo);
            row.setFileDetails(fileDetails);
            row.setStatus(FileWebhookResponseStatus.PENDING);
            row.setRequestedBy(userRepository.getReferenceById(principalId));
            row.setCreatedAt(now);
            responseRepository.save(row);
            createdIds.add(row.getId());
        }
        scheduleAfterCommit(createdIds);
        return createdIds;
    }

    @Transactional
    public void retryResponse(int fileInfoId, int responseId, int principalId) {
        FileInfo fileInfo = fileInfoRepository.findById(fileInfoId)
                .orElseThrow(() -> new ResourceNotFoundException("file not found: id=" + fileInfoId));
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileInfo);

        FileWebhookResponse row = responseRepository.findById(responseId)
                .filter(r -> r.getFileInfo().getId().equals(fileInfoId))
                .orElseThrow(() -> new ResourceNotFoundException("webhook response not found: id=" + responseId));

        if (row.getStatus() != FileWebhookResponseStatus.FAILED || !row.getRule().covers(fileInfo.getFolder())) {
            throw new InvalidDataException("response cannot be retried", "folderWebhook.error.retry");
        }
        row.setStatus(FileWebhookResponseStatus.PENDING);
        row.setHttpStatus(null);
        row.setResponseJson(null);
        row.setErrorMessage(null);
        row.setSentAt(null);
        row.setCompletedAt(null);

        actionHistoryService.saveActionHistory(EntityEnum.FileWebhookResponse, row.getId(),
                ActionEnum.UPDATE_VALUES, principalId, "RETRY_FOLDER_WEBHOOK",
                "fileInfoId=" + fileInfoId + ", responseId=" + responseId);

        scheduleAfterCommit(List.of(row.getId()));
    }

    public byte[] exportRulesExcel(int principalId) {
        List<RuleView> rules = listRules(principalId);
        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        wb.addSheet("وب‌هوک‌های ارسال فایل پوشه",
                List.of("عنوان", "پوشه هدف", "شامل زیرپوشه‌ها", "آدرس وب‌هوک", "وضعیت", "مهلت (ثانیه)", "ایجادکننده", "تاریخ ایجاد",
                        "پسوند", "نوع بارگذاری", "حداقل بایت", "حداکثر بایت", "شناسه نقش", "شناسه واحد"),
                rules.stream().map(r -> List.of(
                        r.name(),
                        r.folderLabel(),
                        r.includeSubfolders() ? "بله" : "خیر",
                        r.url(),
                        r.enabled() ? "فعال" : "غیرفعال",
                        String.valueOf(r.timeoutSeconds()),
                        r.createdByUsername(),
                        jalaliDate.format(r.createdAt()), r.extensions(), r.uploadKind().name(),
                        java.util.Objects.toString(r.conditions().minBytes(), ""),
                        java.util.Objects.toString(r.conditions().maxBytes(), ""),
                        java.util.Objects.toString(r.conditions().actorRoleId(), ""),
                        java.util.Objects.toString(r.conditions().actorUnitId(), "")
                )).toList());
        return wb.toBytes();
    }

    private void scheduleAfterCommit(List<Integer> responseIds) {
        if (responseIds.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    responseIds.forEach(dispatcher::dispatchAsync);
                }
            });
        } else {
            responseIds.forEach(dispatcher::dispatchAsync);
        }
    }

    /** A secret as typed, or none; one too long is refused - cut, it would sign what the receiver cannot check. */
    private static String secretOf(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String s = value.strip();
        if (s.length() > maxLen) {
            throw new InvalidDataException("secret too long", "webhook.invalid.secretTooLong", maxLen);
        }
        return s;
    }

    private static String blankToNull(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String s = value.strip();
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static RuleView toRuleView(FolderWebhookRule r) {
        Folder f = r.getFolder();
        String label = (f.getKeyPath() == null || f.getKeyPath().isBlank())
                ? f.getDisplayName() : f.getDisplayName() + " [" + f.getKeyPath() + "]";
        return new RuleView(
                r.getId(), r.getExternalId(), r.getName(), f.getId(), label,
                r.isIncludeSubfolders(), r.getUrl(),
                r.getSigningSecret() != null && !r.getSigningSecret().isBlank(),
                r.getAuthHeaderName(),
                r.getAuthHeaderName() != null && r.getAuthHeaderValue() != null,
                r.getTimeoutSeconds(), r.isEnabled(),
                r.getCreatedBy().getUsername(), r.getCreatedAt(), r.getExtensions(), r.getUploadKind(),
                WebhookConditions.orAny(r.getConditions()));
    }

    private static ResponseView toResponseView(FileWebhookResponse r) {
        return new ResponseView(
                r.getId(), r.getExternalId(), r.getRule().getId(), r.getRule().getName(),
                r.getFileInfo().getId(), r.getFileDetails().getId(),
                r.getFileDetails().getFileName(),
                r.getFileDetails().getVersion() == null ? 1 : r.getFileDetails().getVersion(),
                r.getStatus().name(), r.getHttpStatus(), r.getResponseJson(), r.getErrorMessage(),
                r.getRequestedBy().getUsername(), r.getSentAt(), r.getCompletedAt(), r.getCreatedAt());
    }
}
