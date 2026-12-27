package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;

/**
 * What whoever makes the current request holds, for a service that asks again what its handlers asked already (issues 152
 * and 154): a handler that forgets then opens nothing. With no request - a job, the start - there is nobody to ask of.
 */
public final class RequestAuthority {

    private RequestAuthority() {
    }

    /** Whether the request's caller holds one of these, or {@code ADMIN}; true outside a request. */
    public static boolean holdsAny(PermissionEnum... permissions) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication == null || authentication.getAuthorities().stream()
                .anyMatch(held -> PermissionEnum.ADMIN.name().equals(held.getAuthority())
                        || Arrays.stream(permissions).anyMatch(permission -> permission.name().equals(held.getAuthority())));
    }

    public static void requireAdministrator(String what) {
        if (!holdsAny(PermissionEnum.ADMIN)) {
            throw new AccessDeniedException("only an administrator may " + what);
        }
    }
}
