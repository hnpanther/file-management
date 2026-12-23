package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.identity.domain.RoleService;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.identity.security.ActingApiKey;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.file.persistence.UploadChannelLimitRepository;
import com.hnp.filemanagement.file.persistence.UploadPolicyRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Which kinds of file may be uploaded, and how large each may be - a system-wide policy the
 * administrator edits, and an optional policy per role that replaces it for that role.
 *
 * <p><b>Resolution for a person.</b> Each of their roles contributes a set of limits: the role's
 * own policy if it has one, the system-wide policy otherwise. The person may upload what any of
 * those sets allows, up to the largest limit any of them gives for that kind - the union, which
 * is how permissions combine across roles too. A person with no role at all has the system-wide
 * limits.
 *
 * <p><b>An API key</b> holds no role: it has the system-wide limits, unless it has a policy of its own
 * (roadmap 12.7, 2.16.0) - then that alone, as a role's own replaces the system-wide one. Neither its
 * creator's roles nor ADMIN count: a key uploads what its policy says, whoever made it. Asked here,
 * so v1, v2, the S3 surface and a multipart upload's start follow it alike.
 *
 * <p><b>The administrator is the exception</b> (1.9.0): a holder of the ADMIN role may upload every
 * kind the catalogue recognises ({@link ContentTypes#knownExtensions()}), built-in and custom, each
 * up to the server's cap ({@link #administratorLimits}). Computed on every upload rather than
 * stored, so a custom kind added on the content-kinds page is theirs at once, with no policy to
 * edit and nothing to migrate. The catalogue itself still bounds it: a kind the application does
 * not recognise is refused for everyone.
 *
 * <p><b>Where it is enforced.</b> {@link #requireAllowed} is called once, in
 * {@code FileService.newFileDetails}, which every route that stores a file - the form, v1, v2, a
 * new version - passes through, before the catalogue is asked whether the bytes match the
 * extension. There is no earlier check: a bean-validation constraint used to ask the catalogue
 * while the form was still binding, and its refusal reached the page as "enter the information
 * correctly" - the policy's answer, which says what this person may upload, never got a turn.
 *
 * <p><b>Each way in may take less</b> (roadmap 13.22): a {@link UploadChannel} may have a largest size of its
 * own, and it bounds everybody there, administrators and keys with a policy of their own included. So
 * {@link #effectiveLimitsFor} answers for the request being served: the smallest of the server's cap, the
 * channel's size and what the paragraphs above come to.
 *
 * <p><b>The server's own cap.</b> {@code spring.servlet.multipart.max-file-size} is enforced by
 * the container before any of this runs, so a limit above it would never be reached; the page
 * shows the cap and a limit above it is refused on save.
 */
@Service
public class UploadPolicyService {

    private static final Logger logger = LoggerFactory.getLogger(UploadPolicyService.class);

    private static final long MEGABYTE = 1024L * 1024L;

    private final UploadPolicyRepository uploadPolicyRepository;
    private final UploadChannelLimitRepository channelLimitRepository;
    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ActionHistoryService actionHistoryService;

    /**
     * Spring's own multipart cap - not ours to rename, so it stays an {@code @Value} rather than
     * moving into {@code FileManagementProperties} (roadmap 2.1). Every limit sits under it.
     */
    @Value("${spring.servlet.multipart.max-file-size:20MB}")
    private DataSize serverCap;

    public UploadPolicyService(UploadPolicyRepository uploadPolicyRepository,
                               UploadChannelLimitRepository channelLimitRepository, RoleRepository roleRepository,
                               UserRepository userRepository, ApiKeyRepository apiKeyRepository,
                               ActionHistoryService actionHistoryService) {
        this.uploadPolicyRepository = uploadPolicyRepository;
        this.channelLimitRepository = channelLimitRepository;
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.actionHistoryService = actionHistoryService;
    }

    // ---------------------------------------------------------------- reading

    /** The server's multipart cap in whole megabytes - the ceiling every limit sits under. */
    public long serverCapMb() {
        return serverCap.toBytes() / MEGABYTE;
    }

    /**
     * The largest body the request being served may send, of any kind: its channel's size, or the server's cap.
     * What a body that is not multipart - v2, S3, the drive - is cut off at while it is received.
     */
    public long largestBodyBytes() {
        return ceilingOf(UploadChannel.current());
    }

    /** The server's cap, or the channel's own size when it is smaller; null is no channel. */
    private long ceilingOf(UploadChannel channel) {
        long cap = serverCap.toBytes();
        return channel == null ? cap : channelLimitRepository.findById(channel)
                .map(limit -> Math.min(limit.getMaxSizeBytes(), cap)).orElse(cap);
    }

    /**
     * A channel as the settings page shows it.
     *
     * @param ownMb       the size it was given, or null
     * @param effectiveMb the size that holds
     * @param own         whether that is its own, rather than the server's cap
     */
    public record ChannelRow(UploadChannel channel, Long ownMb, long effectiveMb, boolean own) {
    }

    @Transactional(readOnly = true)
    public List<ChannelRow> channelRows() {
        Map<UploadChannel, Long> own = new LinkedHashMap<>();
        channelLimitRepository.findAll().forEach(limit -> own.put(limit.getChannel(), limit.getMaxSizeBytes() / MEGABYTE));
        List<ChannelRow> rows = new ArrayList<>();
        for (UploadChannel channel : UploadChannel.values()) {
            Long mb = own.get(channel);
            boolean holds = mb != null && mb < serverCapMb();
            rows.add(new ChannelRow(channel, mb, holds ? mb : serverCapMb(), holds));
        }
        return rows;
    }

    /** The system-wide limits, extension → bytes, in catalogue order. */
    @Transactional(readOnly = true)
    public Map<String, Long> globalLimits() {
        return inCatalogueOrder(globalLimitsRaw());
    }

    /** A role's own limits, or empty when the role is governed by the system-wide policy. */
    @Transactional(readOnly = true)
    public Optional<Map<String, Long>> roleLimits(int roleId) {
        return uploadPolicyRepository.findByRoleId(roleId).map(policy -> inCatalogueOrder(policy.limits()));
    }

    /** An API key's own limits, or empty when the key follows the system-wide policy (roadmap 12.7). */
    @Transactional(readOnly = true)
    public Optional<Map<String, Long>> apiKeyLimits(int apiKeyId) {
        return uploadPolicyRepository.findByApiKeyId(apiKeyId).map(policy -> inCatalogueOrder(policy.limits()));
    }

    /** The ids of the API keys with a policy of their own. */
    @Transactional(readOnly = true)
    public Set<Integer> apiKeysWithOwnPolicy() {
        return Set.copyOf(uploadPolicyRepository.findApiKeyIdsWithOwnPolicy());
    }

    /**
     * What this principal may upload: extension → bytes, in catalogue order. Resolved from the
     * roles of the person; for a request with an API key, from the key's own policy, or the
     * system-wide one when it has none - and none of it above what the request's channel takes.
     */
    @Transactional(readOnly = true)
    public Map<String, Long> effectiveLimitsFor(int principalId) {
        return effectiveLimitsFor(principalId, UploadChannel.current());
    }

    private Map<String, Long> effectiveLimitsFor(int principalId, UploadChannel channel) {
        Map<String, Long> limits = policyLimitsFor(principalId);
        if (channel == null) {
            return limits;
        }
        long ceiling = ceilingOf(channel);
        Map<String, Long> bounded = new LinkedHashMap<>();
        limits.forEach((extension, limit) -> bounded.put(extension, Math.min(limit, ceiling)));
        return bounded;
    }

    /** The limits of the person or the key, whichever way the file comes in. */
    private Map<String, Long> policyLimitsFor(int principalId) {
        Integer apiKeyId = ActingApiKey.currentId();
        if (apiKeyId != null) {
            return apiKeyLimits(apiKeyId).orElseGet(this::globalLimits);
        }
        if (roleRepository.userHasRole(principalId, FixedRole.ADMIN.roleName())) {
            return administratorLimits();
        }
        List<Integer> roleIds = uploadPolicyRepository.findRoleIdsOfUser(principalId);
        if (roleIds.isEmpty()) {
            return globalLimits();
        }
        Map<Integer, Map<String, Long>> own = new LinkedHashMap<>();
        for (UploadPolicy policy : uploadPolicyRepository.findByRoleIdIn(roleIds)) {
            own.put(policy.getRole().getId(), policy.limits());
        }
        Map<String, Long> globalLimits = own.size() < roleIds.size() ? globalLimitsRaw() : Map.of();

        Map<String, Long> union = new LinkedHashMap<>();
        for (Integer roleId : roleIds) {
            Map<String, Long> contribution = own.getOrDefault(roleId, globalLimits);
            contribution.forEach((extension, limit) -> union.merge(extension, limit, Math::max));
        }
        return inCatalogueOrder(union);
    }

    /**
     * What a holder of the ADMIN role may upload: every kind the catalogue recognises - the
     * built-in ones and every custom kind registered now - each up to the server's cap, which the
     * container enforces before this is asked anyway. Also what the ADMIN role's upload tab shows.
     */
    public Map<String, Long> administratorLimits() {
        Map<String, Long> everything = new LinkedHashMap<>();
        for (String extension : ContentTypes.knownExtensions()) {
            everything.put(extension, serverCap.toBytes());
        }
        return everything;
    }

    /**
     * The catalogue as a page renders it against a set of limits: every kind, whether these
     * limits list it, and its megabytes - the limit's, or the system-wide one's as a starting
     * value for a kind not listed.
     */
    @Transactional(readOnly = true)
    public List<UploadRuleRowDTO> rowsFor(Map<String, Long> limits) {
        Map<String, Long> fallback = globalLimitsRaw();
        List<UploadRuleRowDTO> rows = new ArrayList<>();
        for (String extension : ContentTypes.knownExtensions()) {
            boolean allowed = limits.containsKey(extension);
            long bytes = allowed ? limits.get(extension) : fallback.getOrDefault(extension, serverCap.toBytes());
            rows.add(new UploadRuleRowDTO(extension, ContentTypes.mediaTypeOf(extension).orElse(""), allowed,
                    Math.max(1, bytes / MEGABYTE)));
        }
        return rows;
    }

    // ---------------------------------------------------------------- enforcing

    /**
     * Refuses the upload if the principal's limits do not list its extension, or list it with a
     * smaller size than the file. The extension is read from the file name; whether the bytes are
     * what it says is {@link ContentTypes#detect}'s job, asked right after this.
     */
    public void requireAllowed(int principalId, MultipartFile file) {
        requireAllowed(principalId, file.getOriginalFilename(), file.getSize(),
                file instanceof GeneratedContent ? null : UploadChannel.current());
    }

    /** Early admission for a streaming transport. FileService checks the actual bytes again. */
    @Transactional(readOnly = true)
    public void requireAllowed(int principalId, String name, long size) {
        requireAllowed(principalId, name, size, UploadChannel.current());
    }

    /**
     * Refuses a file larger than its channel takes, whatever its kind and whoever sends it - before it is read,
     * where reading it is what costs. {@link #requireAllowed} asks it too.
     */
    @Transactional(readOnly = true)
    public void requireSize(String name, long size) {
        requireSize(name, size, UploadChannel.current());
    }

    private void requireSize(String name, long size, UploadChannel channel) {
        long ceiling = ceilingOf(channel);
        if (size <= ceiling) {
            return;
        }
        logger.info("upload refused: channel={} size={} limit={}", channel, size, ceiling);
        if (channel != null && channel.isPage()) {
            throw UploadRefusedException.tooLarge(extensionOf(name), size, ceiling, List.of());
        }
        throw new MaxUploadSizeExceededException(ceiling);
    }

    private static String extensionOf(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private void requireAllowed(int principalId, String name, long size, UploadChannel channel) {
        String extension = extensionOf(name);
        if (channel != null && !channel.isPage()) {
            requireSize(name, size, channel);
        }
        Map<String, Long> limits = effectiveLimitsFor(principalId, channel);
        List<String> allowed = List.copyOf(limits.keySet());
        Long limit = limits.get(extension);
        if (limit == null) {
            logger.info("upload refused: principal={} extension={} allowed={}", principalId, extension, allowed);
            throw UploadRefusedException.typeNotAllowed(extension, allowed);
        }
        if (size > limit) {
            logger.info("upload refused: principal={} extension={} size={} limit={}", principalId, extension, size, limit);
            throw UploadRefusedException.tooLarge(extension, size, limit, allowed);
        }
    }

    // ---------------------------------------------------------------- editing

    /**
     * Gives the channels these sizes (channel → megabytes); one that is missing or null has none of its own again.
     */
    @Transactional
    public void saveChannelLimits(Map<UploadChannel, Long> limitsMb, int principalId) {
        List<UploadChannelLimit> limits = new ArrayList<>();
        for (UploadChannel channel : UploadChannel.values()) {
            Long mb = limitsMb.get(channel);
            if (mb == null) {
                continue;
            }
            if (mb < 1 || mb > serverCapMb()) {
                throw new InvalidDataException("the limit of " + channel + " is " + mb + " MB, not between 1 and the server limit of "
                        + serverCapMb() + " MB (spring.servlet.multipart.max-file-size)");
            }
            limits.add(new UploadChannelLimit(channel, mb * MEGABYTE));
        }
        channelLimitRepository.findAll().stream()
                .filter(limit -> limitsMb.get(limit.getChannel()) == null).forEach(channelLimitRepository::delete);
        channelLimitRepository.saveAll(limits);
        actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, global().getId(), ActionEnum.UPDATE_VALUES,
                principalId, "UPDATE UPLOAD_CHANNEL_LIMITS", "UPDATE UPLOAD_CHANNEL_LIMITS, MB=" + limits.stream()
                        .map(limit -> limit.getChannel() + ":" + limit.getMaxSizeBytes() / MEGABYTE).toList());
    }

    /** Replaces the system-wide policy with these limits (extension → megabytes). */
    @Transactional
    public void saveGlobal(Map<String, Long> limitsMb, int principalId) {
        UploadPolicy policy = global();
        policy.replaceRules(validated(limitsMb));
        policy.setUpdatedBy(userRepository.getReferenceById(principalId));
        uploadPolicyRepository.save(policy);
        actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, policy.getId(), ActionEnum.UPDATE_VALUES,
                principalId, "UPDATE UPLOAD_POLICY", "UPDATE UPLOAD_POLICY, global, kinds=" + limitsMb.keySet());
    }

    /**
     * Gives the role a policy of its own with these limits (extension → megabytes), or - with
     * {@code null} - takes its own policy away so the system-wide one governs it again.
     */
    @Transactional
    public void saveForRole(int roleId, Map<String, Long> limitsMb, int principalId) {
        Role role = roleRepository.findById(roleId).orElseThrow(
                () -> new ResourceNotFoundException("role with id=" + roleId + " doesn't exists"));
        // The fixed roles follow the system-wide policy, and nothing but that page changes it.
        RoleService.requireEditable(role);
        Optional<UploadPolicy> existing = uploadPolicyRepository.findByRoleId(roleId);

        if (limitsMb == null) {
            if (existing.isPresent()) {
                uploadPolicyRepository.delete(existing.get());
                actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, existing.get().getId(), ActionEnum.DELETE,
                        principalId, "DELETE UPLOAD_POLICY", "DELETE UPLOAD_POLICY, role=" + role.getRoleName());
            }
            return;
        }

        UploadPolicy policy = existing.orElseGet(() -> {
            UploadPolicy created = new UploadPolicy();
            created.setRole(role);
            created.setCreatedBy(userRepository.getReferenceById(principalId));
            return created;
        });
        policy.replaceRules(validated(limitsMb));
        policy.setUpdatedBy(userRepository.getReferenceById(principalId));
        policy = uploadPolicyRepository.save(policy);
        actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, policy.getId(),
                existing.isPresent() ? ActionEnum.UPDATE_VALUES : ActionEnum.CREATE,
                principalId, "SAVE UPLOAD_POLICY", "SAVE UPLOAD_POLICY, role=" + role.getRoleName() + ", kinds=" + limitsMb.keySet());
    }

    /**
     * Gives {@code targetRoleId} a copy of {@code sourceRoleId}'s own policy - the same kinds and
     * limits, in a row of its own - or nothing, when the source follows the system-wide one. What a
     * role copy ({@code RoleService.copyRole}) does with the third part of a role.
     */
    @Transactional
    public void copyRolePolicy(int sourceRoleId, int targetRoleId, int principalId) {
        Optional<UploadPolicy> source = uploadPolicyRepository.findByRoleId(sourceRoleId);
        if (source.isEmpty()) {
            return;
        }
        Role target = roleRepository.findById(targetRoleId).orElseThrow(
                () -> new ResourceNotFoundException("role with id=" + targetRoleId + " doesn't exists"));
        UploadPolicy copy = new UploadPolicy();
        copy.setRole(target);
        copy.setCreatedBy(userRepository.getReferenceById(principalId));
        copy.replaceRules(source.get().limits());
        copy = uploadPolicyRepository.save(copy);
        actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, copy.getId(), ActionEnum.CREATE,
                principalId, "COPY UPLOAD_POLICY", "COPY UPLOAD_POLICY from role id=" + sourceRoleId
                        + " to role=" + target.getRoleName() + ", kinds=" + copy.limits().keySet());
    }

    /**
     * Refuses limits (extension → megabytes) a policy could not hold - a kind the catalogue does not
     * know, a size under 1 MB or above the server's cap - as saving them would; for a caller that must
     * know before it writes anything else (a key is not made with a policy that would be refused).
     */
    public void requireValid(Map<String, Long> limitsMb) {
        validated(limitsMb);
    }

    /**
     * Gives the API key a policy of its own with these limits (extension → megabytes), or - with
     * {@code null} - takes its own away so the system-wide one governs it again (roadmap 12.7). An own
     * policy with nothing in it means the key may upload nothing, as a role's does.
     */
    @Transactional
    public void saveForApiKey(int apiKeyId, Map<String, Long> limitsMb, int principalId) {
        ApiKey apiKey = apiKeyRepository.findById(apiKeyId).orElseThrow(
                () -> new ResourceNotFoundException("api key with id=" + apiKeyId + " doesn't exists"));
        Optional<UploadPolicy> existing = uploadPolicyRepository.findByApiKeyId(apiKeyId);

        if (limitsMb == null) {
            if (existing.isPresent()) {
                uploadPolicyRepository.delete(existing.get());
                actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, existing.get().getId(), ActionEnum.DELETE,
                        principalId, "DELETE UPLOAD_POLICY", "DELETE UPLOAD_POLICY, apiKey=" + apiKey.getKeyId());
            }
            return;
        }

        Map<String, Long> limits = validated(limitsMb);
        UploadPolicy policy = existing.orElseGet(() -> {
            UploadPolicy created = new UploadPolicy();
            created.setApiKey(apiKey);
            created.setCreatedBy(userRepository.getReferenceById(principalId));
            return created;
        });
        policy.replaceRules(limits);
        policy.setUpdatedBy(userRepository.getReferenceById(principalId));
        policy = uploadPolicyRepository.save(policy);
        actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, policy.getId(),
                existing.isPresent() ? ActionEnum.UPDATE_VALUES : ActionEnum.CREATE,
                principalId, "SAVE UPLOAD_POLICY", "SAVE UPLOAD_POLICY, apiKey=" + apiKey.getKeyId() + ", kinds=" + limits.keySet());
    }

    /**
     * Gives {@code targetApiKeyId} a copy of {@code sourceApiKeyId}'s own policy, or nothing when the
     * source follows the system-wide one - what replacing a revoked key ({@code ApiKeyService.reissue})
     * does, so that the new key may upload what the old one might.
     */
    @Transactional
    public void copyApiKeyPolicy(int sourceApiKeyId, int targetApiKeyId, int principalId) {
        Optional<UploadPolicy> source = uploadPolicyRepository.findByApiKeyId(sourceApiKeyId);
        if (source.isEmpty()) {
            return;
        }
        ApiKey target = apiKeyRepository.findById(targetApiKeyId).orElseThrow(
                () -> new ResourceNotFoundException("api key with id=" + targetApiKeyId + " doesn't exists"));
        UploadPolicy copy = new UploadPolicy();
        copy.setApiKey(target);
        copy.setCreatedBy(userRepository.getReferenceById(principalId));
        copy.replaceRules(source.get().limits());
        copy = uploadPolicyRepository.save(copy);
        actionHistoryService.saveActionHistory(EntityEnum.UploadPolicy, copy.getId(), ActionEnum.CREATE,
                principalId, "COPY UPLOAD_POLICY", "COPY UPLOAD_POLICY from api key id=" + sourceApiKeyId
                        + " to apiKey=" + target.getKeyId() + ", kinds=" + copy.limits().keySet());
    }

    // ---------------------------------------------------------------- pieces

    /** The system-wide row for writing, created if an installation somehow lacks it. */
    private UploadPolicy global() {
        return uploadPolicyRepository.findGlobal().orElseGet(() -> {
            logger.warn("no system-wide upload policy row; creating one with the default kinds at the server cap");
            UploadPolicy created = new UploadPolicy();
            created.replaceRules(defaultLimits());
            return uploadPolicyRepository.save(created);
        });
    }

    /** The system-wide limits for reading; the defaults if the row is missing, without writing anything. */
    private Map<String, Long> globalLimitsRaw() {
        return uploadPolicyRepository.findGlobal().map(UploadPolicy::limits).orElseGet(this::defaultLimits);
    }

    /** The nine default kinds, each at the server cap - what V2.6 seeded. */
    private Map<String, Long> defaultLimits() {
        Map<String, Long> defaults = new LinkedHashMap<>();
        for (String extension : ContentTypes.knownExtensions()) {
            if (ContentTypes.defaultExtensions().contains(extension)) {
                defaults.put(extension, serverCap.toBytes());
            }
        }
        return defaults;
    }

    /** Megabytes in, bytes out; every kind catalogued, every limit within (0, server cap]. */
    private Map<String, Long> validated(Map<String, Long> limitsMb) {
        Map<String, Long> bytes = new LinkedHashMap<>();
        for (String extension : ContentTypes.knownExtensions()) {
            Long mb = limitsMb.get(extension);
            if (mb == null) {
                continue;
            }
            if (mb < 1) {
                throw new InvalidDataException("limit for ." + extension + " must be at least 1 MB");
            }
            if (mb * MEGABYTE > serverCap.toBytes()) {
                throw new InvalidDataException("limit for ." + extension + " is " + mb + " MB, above the server limit of "
                        + serverCapMb() + " MB (spring.servlet.multipart.max-file-size)");
            }
            bytes.put(extension, mb * MEGABYTE);
        }
        for (String extension : limitsMb.keySet()) {
            if (!ContentTypes.knownExtensions().contains(extension)) {
                throw new InvalidDataException("file type ." + extension + " cannot be allowed: the application does not recognise it");
            }
        }
        return bytes;
    }

    private static Map<String, Long> inCatalogueOrder(Map<String, Long> limits) {
        Map<String, Long> ordered = new LinkedHashMap<>();
        for (String extension : ContentTypes.knownExtensions()) {
            if (limits.containsKey(extension)) {
                ordered.put(extension, limits.get(extension));
            }
        }
        return ordered;
    }

    /** Whole megabytes for a byte count, for messages; never less than one. */
    public static long megabytesOf(long bytes) {
        return Math.max(1, Math.round(bytes / (double) MEGABYTE));
    }

    /** The posted form as extension → megabytes, keeping only the ticked kinds. */
    public static Map<String, Long> limitsFrom(Collection<String> allowed, Map<String, Long> maxMb) {
        Map<String, Long> limits = new LinkedHashMap<>();
        if (allowed == null) {
            return limits;
        }
        for (String extension : allowed) {
            Long mb = maxMb == null ? null : maxMb.get(extension);
            limits.put(extension, mb == null ? 0L : mb);
        }
        return limits;
    }
}
