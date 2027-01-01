package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.doccontrol.document.persistence.UserSignatureRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlAuditPort;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Manages self-hosted user signature images (PNG/JPEG) used when stamping controlled Word
 * ({@code .docx}) documents with approver signatures (ISO 9001 §7.5).
 */
@Service
@Transactional(readOnly = true)
public class UserSignatureService {

    public static final int MAX_SIGNATURE_BYTES = 512 * 1024;

    public record SignatureDTO(int userId, String displayTitle, String contentType,
                               byte[] imageBytes, Instant updatedAt) {}

    private final UserSignatureRepository repository;
    private final DocControlIdentityPort identityPort;
    private final DocControlAuditPort auditPort;
    private final Clock clock;

    public UserSignatureService(UserSignatureRepository repository,
                                   DocControlIdentityPort identityPort,
                                   DocControlAuditPort auditPort,
                                   Clock clock) {
        this.repository = repository;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    public Optional<SignatureDTO> findByUserId(int userId) {
        return repository.findByUserId(userId).map(this::toDto);
    }

    /** Every signature without its image: a page asks for each image by itself, and half a megabyte a person is not a list's. */
    public java.util.List<SignatureDTO> listAll() {
        return repository.findAllWithoutImage();
    }

    public Map<Integer, SignatureDTO> mapByUserIds(Collection<Integer> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        return repository.findByUserIdIn(userIds).stream()
                .map(this::toDto)
                .collect(Collectors.toMap(SignatureDTO::userId, Function.identity(), (a, b) -> a));
    }

    @Transactional
    public SignatureDTO saveSignature(int targetUserId, String displayTitle, byte[] imageBytes, int principalId) {
        requireCanManageSignature(targetUserId, principalId);
        if (imageBytes == null || imageBytes.length == 0) {
            throw new InvalidDataException("signature image file is required", "docControl.signature.error.invalidImage");
        }
        if (imageBytes.length > MAX_SIGNATURE_BYTES) {
            throw new InvalidDataException("signature image exceeds 512 KB limit", "docControl.signature.error.tooLarge");
        }
        String contentType = detectSafeImageType(imageBytes);
        if (contentType == null) {
            throw new InvalidDataException("only PNG or JPEG signature images are accepted",
                    "docControl.signature.error.invalidImage");
        }

        Instant now = Instant.now(clock);
        UserSignature entity = repository.findByUserId(targetUserId).orElseGet(() -> {
            UserSignature created = new UserSignature();
            created.setUserId(targetUserId);
            return created;
        });
        entity.setDisplayTitle(displayTitle != null && !displayTitle.isBlank() ? displayTitle.trim() : null);
        entity.setContentType(contentType);
        entity.setImageBytes(imageBytes.clone());
        entity.setUpdatedByUserId(principalId);
        entity.setUpdatedAt(now);
        repository.save(entity);

        auditPort.record(EntityEnum.ControlledDocument, targetUserId, ActionEnum.UPDATE_VALUES, principalId,
                "SAVE USER SIGNATURE", "Save IMS signature image for user id=" + targetUserId);
        return toDto(entity);
    }

    @Transactional
    public void deleteSignature(int targetUserId, int principalId) {
        requireCanManageSignature(targetUserId, principalId);
        repository.findByUserId(targetUserId).ifPresent(existing -> {
            repository.delete(existing);
            auditPort.record(EntityEnum.ControlledDocument, targetUserId, ActionEnum.DELETE, principalId,
                    "DELETE USER SIGNATURE", "Delete IMS signature image for user id=" + targetUserId);
        });
    }

    private void requireCanManageSignature(int targetUserId, int principalId) {
        if (!identityPort.isAdmin(principalId)) {
            throw new AccessDeniedException("only administrators may manage user signatures (target userId=" + targetUserId + ")");
        }
    }

    static String detectSafeImageType(byte[] bytes) {
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A) {
            return "image/png";
        }
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        return null;
    }

    private SignatureDTO toDto(UserSignature entity) {
        return new SignatureDTO(entity.getUserId(), entity.getDisplayTitle(), entity.getContentType(),
                entity.getImageBytes(), entity.getUpdatedAt());
    }
}
