package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** How large a workbook of people may be (issue 145): refused before POI holds it, and nobody made of it. */
class UserExcelImportLimitTest {

    private static final int PRINCIPAL = 7;

    private UserService userService;
    private UserExcelService service;

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        service = new UserExcelService(mock(UserRepository.class), userService, mock(RoleService.class));
    }

    @Test
    @DisplayName("a file of any size is read no further than the limit, and refused")
    void larger() {
        Endless endless = new Endless();
        assertThat(codeOf(endless)).isEqualTo("user.import.error.tooLarge");
        assertThat(endless.read).isLessThanOrEqualTo(UserExcelService.MAX_BYTES + 64 * 1024L);
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("a small file that unpacks to more than the limit is refused, whichever part of it is large")
    void unpacksToMore() throws IOException {
        byte[] bomb = with(people(1), "xl/media/large.xml", UserExcelService.MAX_BYTES);
        assertThat(bomb.length).isLessThan(200 * 1024);
        assertThat(codeOf(new ByteArrayInputStream(bomb))).isEqualTo("user.import.error.tooLarge");
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("what is no workbook is said to be none")
    void noWorkbook() {
        assertThat(codeOf(new ByteArrayInputStream("not a workbook".getBytes()))).isEqualTo("user.import.error.invalidFormat");
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("two thousand people of one file, one refused by the rules and one already there: the rest are made, each row said")
    void manyPeople() {
        doThrow(new InvalidDataException("there already")).when(userService)
                .createUser(org.mockito.ArgumentMatchers.argThat(user -> user != null && "person5".equals(user.getUsername())), anyInt());

        UserExcelService.ImportResult result = service.importUsers(new ByteArrayInputStream(people(2_000)), PRINCIPAL);

        assertThat(result.createdCount()).isEqualTo(1_998);
        assertThat(result.errors()).extracting(UserExcelService.RowError::rowNumber).containsExactly(5, 7);
        assertThat(result.errors()).extracting(UserExcelService.RowError::username).containsExactly("person3", "person5");
        ArgumentCaptor<UserDTO> made = ArgumentCaptor.forClass(UserDTO.class);
        verify(userService, times(1_999)).createUser(made.capture(), eq(PRINCIPAL));
        assertThat(made.getAllValues().getLast().getUsername()).isEqualTo("person1999");
    }

    private String codeOf(InputStream file) {
        InvalidDataException refused = catchThrowableOfType(InvalidDataException.class, () -> service.importUsers(file, PRINCIPAL));
        assertThat(refused).as("it was taken").isNotNull();
        return refused.getMessageCode().orElseThrow();
    }

    /** Person 3 has no valid national code. */
    private static byte[] people(int count) {
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(List.of(String.valueOf(1000 + i), "First", "Last", String.format(Locale.ROOT, "0912%07d", i),
                    i == 3 ? "12" : String.format(Locale.ROOT, "%010d", i), "person" + i, "StrongPass#2026", "1", "1", "0", ""));
        }
        return ExcelWorkbookBuilder.singleSheet("people", List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k"), rows);
    }

    private static byte[] with(byte[] workbook, String name, int size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(workbook)); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                zip.putNextEntry(new ZipEntry(entry.getName()));
                in.transferTo(zip);
            }
            zip.putNextEntry(new ZipEntry(name));
            zip.write(new byte[size]);
        }
        return out.toByteArray();
    }

    /** A file that never ends, counting what is read of it. */
    private static final class Endless extends InputStream {
        private long read;

        @Override
        public int read() {
            read++;
            return 'P';
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            java.util.Arrays.fill(buffer, offset, offset + length, (byte) 'P');
            read += length;
            return length;
        }
    }
}
