package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.UploadSpaceException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Where {@link UploadSpaceFilter} sends a form it had no room for: a filter stands outside the reach of
 * {@code GlobalExceptionHandler}, which answers every other refusal of an upload, as a page or as JSON.
 */
@Hidden
@Controller
public class UploadSpaceRefusal {

    //REFUSED_UPLOAD
    @PreAuthorize("isAuthenticated()")
    @RequestMapping({UploadSpaceFilter.REFUSED, "/api" + UploadSpaceFilter.REFUSED})
    public void refused(@RequestAttribute(name = "com.hnp.filemanagement.file.domain.UploadSpaceException", required = false)
                        UploadSpaceException refusal) {
        if (refusal == null) {
            throw new ResourceNotFoundException("no upload was refused");
        }
        throw refusal;
    }
}
