package com.hnp.filemanagement.shared.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies that free-text search terms never reach application logs — even at DEBUG level —
 * across normal searches, Excel exports, tree/folder searches, filters, and rejected search
 * requests (issue 184).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SearchLoggingTest extends DatabaseSupport {

    private static final String ASCII_MARKER = "SENSITIVE-NATIONAL-ID-9876543210";
    private static final String PERSIAN_MARKER = "محرمانه-۹۸۷۶۵۴۳۲۱۰";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;

    private int userId;
    private int folderId;

    @BeforeEach
    void setUp() {
        User user = userRepository.save(TestData.user());
        userId = user.getId();
        folderId = FolderFixture.chain(folderRepository, tagGroupRepository, user).tagId();
    }

    @Test
    @DisplayName("neither plain nor URL-encoded search markers appear in DEBUG logs across search, export, and error endpoints")
    void searchMarkersNeverReachLogs() throws Exception {
        String encodedPersian = URLEncoder.encode(PERSIAN_MARKER, StandardCharsets.UTF_8);

        Logger appLogger = (Logger) LoggerFactory.getLogger("com.hnp.filemanagement");
        Level previousLevel = appLogger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        appLogger.addAppender(appender);
        appLogger.setLevel(Level.DEBUG);
        try {
            UserDetailsImpl principal = principal(
                    PermissionEnum.GET_ALL_FILE_INFO_PAGE,
                    PermissionEnum.GET_ALL_USER_PAGE,
                    PermissionEnum.REST_SEARCH_FOLDER_CONTENT,
                    PermissionEnum.REST_GET_FOLDER_CONTENT,
                    PermissionEnum.REST_SEARCH_FILE_TREE,
                    PermissionEnum.REST_GET_FILE_TREE);

            mockMvc.perform(get("/files/file-info?search=" + ASCII_MARKER).with(user(principal)))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/files/public-files?search=" + encodedPersian))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/files/file-info/export.xlsx?search=" + ASCII_MARKER).with(user(principal)))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/users?search=" + ASCII_MARKER).with(user(principal)))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/users/export.xlsx?search=" + encodedPersian).with(user(principal)))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/resource/folders/search?query=" + ASCII_MARKER + "&folderId=" + folderId)
                            .with(user(principal)))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/resource/files/tree/search?query=" + encodedPersian)
                            .with(user(principal)))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/resource/folders/children?folderId=" + folderId + "&filter=" + ASCII_MARKER)
                            .with(user(principal)))
                    .andExpect(status().isOk());
            // Rejected search (non-existent folderId) must also never leak the marker into logs.
            mockMvc.perform(get("/resource/folders/search?query=" + ASCII_MARKER + "&folderId=999999999")
                            .with(user(principal)))
                    .andExpect(status().is4xxClientError());
        } finally {
            appLogger.detachAppender(appender);
            appLogger.setLevel(previousLevel);
        }

        List<String> loggedMessages = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();

        assertThat(loggedMessages).as("debug logs were captured during the requests").isNotEmpty();
        for (String line : loggedMessages) {
            assertThat(line)
                    .doesNotContain(ASCII_MARKER)
                    .doesNotContain(PERSIAN_MARKER)
                    .doesNotContain(encodedPersian);
        }
    }

    private UserDetailsImpl principal(PermissionEnum... permissions) {
        UserDetailsImpl userDetails = new UserDetailsImpl();
        userDetails.setId(userId);
        userDetails.setUsername("searcher");
        userDetails.setPassword("irrelevant");
        userDetails.setEnabled(1);
        userDetails.setState(0);
        userDetails.setLoginType(0);
        userDetails.setPermissions(List.of(permissions));
        return userDetails;
    }
}
