package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.ZipInputStream;

/**
 * Excel ({@code .xlsx}) export for users & roles and bulk Excel user import with downloadable
 * sample template.
 *
 * <p>Supported import columns (in order):
 * <ol>
 *   <li>Personnel Code ({@code کد پرسنلی})</li>
 *   <li>First Name ({@code نام})</li>
 *   <li>Last Name ({@code نام خانوادگی})</li>
 *   <li>Phone Number ({@code شماره تلفن})</li>
 *   <li>National Code ({@code کد ملی})</li>
 *   <li>Username ({@code نام کاربری})</li>
 *   <li>Password ({@code رمز عبور}) — required for local/either auth, optional for Active Directory only</li>
 *   <li>Auth Type ({@code نوع احراز هویت}): 0/هر دو/BOTH, 1/داخلی/LOCAL, 2/اکتیو دایرکتوری/AD</li>
 *   <li>Enabled ({@code وضعیت}): فعال/1/بله vs غیرفعال/0/خیر</li>
 *   <li>Create Profile Folder ({@code ایجاد پوشه پروفایل}): بله/1/دارد vs خیر/0/ندارد</li>
 *   <li>Email ({@code ایمیل}, optional)</li>
 * </ol>
 */
@Service
public class UserExcelService {

    public record RowError(int rowNumber, String username, String reason) {}

    public record ImportResult(int createdCount, int failedCount, List<RowError> errors) {}

    /**
     * The largest workbook opened, as it is sent and with everything in it unpacked - some 13,000 people
     * (issue 145). POI holds it whole, in 12 to 20 times that much memory: up to 200 MB.
     */
    static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final int MAX_ENTRIES = 1000;
    /** One workbook in memory at a time; it takes a second or two, and the people are made after it. */
    private static final ReentrantLock OPENING = new ReentrantLock();

    private static final List<String> IMPORT_HEADERS = List.of(
            "کد پرسنلی",
            "نام",
            "نام خانوادگی",
            "شماره تلفن",
            "کد ملی",
            "نام کاربری",
            "رمز عبور",
            "نوع احراز هویت",
            "وضعیت",
            "ایجاد پوشه پروفایل",
            "ایمیل"
    );

    private final UserRepository userRepository;
    private final UserService userService;
    private final RoleService roleService;

    public UserExcelService(UserRepository userRepository,
                            UserService userService,
                            RoleService roleService) {
        this.userRepository = userRepository;
        this.userService = userService;
        this.roleService = roleService;
    }

    @Transactional(readOnly = true)
    public byte[] exportUsers(String search) {
        String q = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        List<User> users = userRepository.findAll(Sort.by("id")).stream()
                .filter(u -> q.isEmpty()
                        || contains(u.getUsername(), q)
                        || contains(u.getFirstName(), q)
                        || contains(u.getLastName(), q)
                        || contains(u.getNationalCode(), q)
                        || contains(u.getPhoneNumber(), q)
                        || contains(u.getPersonelCode() == null ? null : String.valueOf(u.getPersonelCode()), q))
                .toList();

        List<String> headers = List.of("شناسه", "کد پرسنلی", "نام", "نام خانوادگی", "نام کاربری",
                "کد ملی", "شماره تلفن", "ایمیل", "نوع احراز هویت", "وضعیت");
        List<List<String>> rows = users.stream().map(u -> List.of(
                String.valueOf(u.getId()),
                u.getPersonelCode() != null ? String.valueOf(u.getPersonelCode()) : "",
                nvl(u.getFirstName()),
                nvl(u.getLastName()),
                nvl(u.getUsername()),
                nvl(u.getNationalCode()),
                nvl(u.getPhoneNumber()),
                nvl(u.getEmail()),
                loginTypeLabel(u.getLoginType()),
                u.getEnabled() == 1 ? "فعال" : "غیرفعال"
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("کاربران", headers, rows);
    }

    @Transactional(readOnly = true)
    public byte[] exportRoles() {
        List<RoleDTO> roles = roleService.getAllRoles();
        List<String> headers = List.of("شناسه", "نام نقش", "نوع نقش");
        List<List<String>> rows = roles.stream().map(r -> List.of(
                r.getId() != null ? String.valueOf(r.getId()) : "",
                nvl(r.getRoleName()),
                r.isFixed() ? "ثابت سیستمی" : "سفارشی"
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("نقش‌ها", headers, rows);
    }

    /** Builds a clean RTL Excel template with sample rows and valid-value guidance for user import. */
    public byte[] buildImportTemplate() {
        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        wb.addSheet("کاربران", IMPORT_HEADERS, List.of(
                List.of("2051", "علی", "رضایی", "09121234567", "0012345678", "a.rezaei",
                        "StrongPass#2026", "داخلی", "فعال", "بله", "a.rezaei@company.local"),
                List.of("2052", "سارا", "کریمی", "09129876543", "0098765432", "s.karimi",
                        "", "اکتیو دایرکتوری", "فعال", "خیر", "")
        ));
        wb.addSheet("راهنمای ستون‌ها",
                List.of("ستون", "الزامی", "مقادیر مجاز و توضیحات"),
                List.of(
                        List.of("کد پرسنلی", "بله", "عدد یکتا (مثلاً 2051)"),
                        List.of("نام / نام خانوادگی", "بله", "متن فارسی یا انگلیسی"),
                        List.of("شماره تلفن", "بله", "۱۱ رقم با صفر ابتدا (مثلاً 09121234567) — یکتا"),
                        List.of("کد ملی", "بله", "۱۰ رقم (مثلاً 0012345678) — یکتا"),
                        List.of("نام کاربری", "بله", "یکتا بدون فاصله (مثلاً a.rezaei)"),
                        List.of("رمز عبور", "برای داخلی بله", "مطابق سیاست رمز عبور سامانه؛ برای اکتیو دایرکتوری می‌تواند خالی باشد"),
                        List.of("نوع احراز هویت", "اختیاری (پیش‌فرض: هر دو)", "«هر دو» یا 0 | «داخلی» یا 1 | «اکتیو دایرکتوری» یا 2"),
                        List.of("وضعیت", "اختیاری (پیش‌فرض: فعال)", "«فعال» / 1 / بله | «غیرفعال» / 0 / خیر"),
                        List.of("ایجاد پوشه پروفایل", "اختیاری (پیش‌فرض: بله)", "«بله» / 1 / دارد | «خیر» / 0 / ندارد"),
                        List.of("ایمیل", "اختیاری", "در صورت وارد شدن باید یکتا باشد")
                ));
        return wb.toBytes();
    }

    /**
     * Imports users row-by-row from an {@code .xlsx} workbook. Each row runs in its own isolated
     * {@link UserService#createUser} transaction so one invalid or duplicate row never cancels the
     * valid rows around it; every failure is collected with its 1-based Excel row number.
     *
     * <p>The workbook is read into its rows and closed before the first person is made: making
     * thousands takes minutes, and what is opened costs some twenty times its size in memory.
     */
    public ImportResult importUsers(InputStream xlsxStream, int principalId) {
        if (xlsxStream == null) {
            throw new InvalidDataException("Excel file is required", "user.import.error.empty");
        }
        int created = 0;
        List<RowError> errors = new ArrayList<>();
        for (ImportRow row : readRows(xlsxStream)) {
            try {
                if (row.refusal() != null) {
                    throw row.refusal();
                }
                userService.createUser(row.user(), principalId);
                created++;
            } catch (RuntimeException ex) {
                errors.add(new RowError(row.number(), row.username(), ex.getMessage()));
            }
        }
        return new ImportResult(created, errors.size(), errors);
    }

    /** A row as it was read: the person it asks for, or why it asks for none. It holds a password, so it prints neither. */
    private record ImportRow(int number, String username, UserDTO user, RuntimeException refusal) {
        @Override
        public String toString() {
            return "ImportRow#" + number;
        }
    }

    private List<ImportRow> readRows(InputStream xlsxStream) {
        OPENING.lock();
        try {
            // One byte more than is taken, never the file: its size is whatever the server's cap lets in.
            byte[] packed = xlsxStream.readNBytes(MAX_BYTES + 1);
            requireSmall(packed);
            List<ImportRow> rows = new ArrayList<>();
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(packed))) {
                if (workbook.getNumberOfSheets() == 0) {
                    throw new InvalidDataException("Excel workbook has no sheets", "user.import.error.empty");
                }
                Sheet sheet = workbook.getSheetAt(0);
                int lastRow = sheet.getLastRowNum();
                for (int r = 1; r <= lastRow; r++) {
                    Row row = sheet.getRow(r);
                    if (row == null || isRowBlank(row, formatter)) {
                        continue;
                    }
                    String username = cellText(row, 5, formatter);
                    try {
                        rows.add(new ImportRow(r + 1, username, parseRow(row, formatter), null));
                    } catch (RuntimeException ex) {
                        rows.add(new ImportRow(r + 1, username, null, ex));
                    }
                }
            }
            return rows;
        } catch (InvalidDataException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new InvalidDataException("invalid .xlsx Excel file: " + e.getMessage(),
                    "user.import.error.invalidFormat");
        } finally {
            OPENING.unlock();
        }
    }

    /** Refuses a workbook that is larger than {@link #MAX_BYTES}, as it is or unpacked, before POI opens it. */
    private static void requireSmall(byte[] packed) throws IOException {
        long unpacked = 0;
        int entries = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(packed))) {
            while (packed.length <= MAX_BYTES && zip.getNextEntry() != null) {
                if (++entries > MAX_ENTRIES) {
                    throw new IOException("more than " + MAX_ENTRIES + " entries");
                }
                int read;
                while (unpacked <= MAX_BYTES && (read = zip.read(buffer)) != -1) {
                    unpacked += read;
                }
                if (unpacked > MAX_BYTES) {
                    break;
                }
            }
        }
        if (packed.length > MAX_BYTES || unpacked > MAX_BYTES) {
            throw new InvalidDataException("Excel file larger than " + MAX_BYTES + " bytes, packed or unpacked",
                    "user.import.error.tooLarge", MAX_BYTES / (1024 * 1024));
        }
    }

    private UserDTO parseRow(Row row, DataFormatter formatter) {
        String personelRaw = toAsciiDigits(cellText(row, 0, formatter));
        String firstName = cellText(row, 1, formatter);
        String lastName = cellText(row, 2, formatter);
        String phoneRaw = toAsciiDigits(cellText(row, 3, formatter));
        String nationalRaw = toAsciiDigits(cellText(row, 4, formatter));
        String username = cellText(row, 5, formatter);
        String password = cellText(row, 6, formatter);
        String authTypeRaw = cellText(row, 7, formatter);
        String enabledRaw = cellText(row, 8, formatter);
        String createHomeRaw = cellText(row, 9, formatter);
        String email = cellText(row, 10, formatter);

        if (personelRaw.isEmpty()) {
            throw new InvalidDataException("کد پرسنلی الزامی است");
        }
        int personelCode;
        try {
            personelCode = Integer.parseInt(personelRaw);
        } catch (NumberFormatException e) {
            throw new InvalidDataException("کد پرسنلی نامعتبر است: " + personelRaw);
        }
        if (firstName.isEmpty() || lastName.isEmpty()) {
            throw new InvalidDataException("نام و نام خانوادگی الزامی است");
        }
        if (username.isEmpty() || username.contains(" ")) {
            throw new InvalidDataException("نام کاربری الزامی است و نباید شامل فاصله باشد");
        }
        String phone = normalizePhone(phoneRaw);
        if (phone.length() != 11) {
            throw new InvalidDataException("شماره تلفن باید ۱۱ رقم باشد: " + phoneRaw);
        }
        String nationalCode = normalizeNationalCode(nationalRaw);
        if (nationalCode.length() != 10) {
            throw new InvalidDataException("کد ملی باید ۱۰ رقم باشد: " + nationalRaw);
        }

        int loginType = parseLoginType(authTypeRaw);
        boolean enabled = parseBooleanDefault(enabledRaw, true);
        boolean createHome = parseBooleanDefault(createHomeRaw, true);

        String effectivePassword = password;
        if (loginType == PasswordPolicyService.LOGIN_TYPE_AD_ONLY) {
            if (effectivePassword.isEmpty()) {
                // AD-only users never authenticate with the local hash; store an unguessable random placeholder.
                effectivePassword = "AdOnly!" + UUID.randomUUID();
            }
        } else if (effectivePassword.isEmpty()) {
            throw new InvalidDataException("رمز عبور برای کاربر داخلی الزامی است");
        }

        UserDTO dto = new UserDTO();
        dto.setPersonelCode(personelCode);
        dto.setFirstName(firstName);
        dto.setLastName(lastName);
        dto.setPhoneNumber(phone);
        dto.setNationalCode(nationalCode);
        dto.setUsername(username);
        dto.setPassword(effectivePassword);
        dto.setLoginType(loginType);
        dto.setEnabled(enabled ? 1 : 0);
        dto.setCreateHome(createHome);
        dto.setEmail(email.isEmpty() ? null : email);
        return dto;
    }

    private static int parseLoginType(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        String v = toAsciiDigits(raw).trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "0", "both", "either", "هر دو", "هردو", "داخلی و اکتیو دایرکتوری" -> 0;
            case "1", "local", "داخلی", "محلی", "فقط داخلی" -> 1;
            case "2", "ad", "active directory", "active_directory", "ldap", "اکتیو دایرکتوری", "اکتیودایرکتوری", "فقط اکتیو دایرکتوری" -> 2;
            default -> throw new InvalidDataException("نوع احراز هویت نامعتبر است: " + raw);
        };
    }

    private static boolean parseBooleanDefault(String raw, boolean defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String v = toAsciiDigits(raw).trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "1", "true", "yes", "active", "enabled", "فعال", "بله", "دارد", "آری" -> true;
            case "0", "false", "no", "inactive", "disabled", "غیرفعال", "خیر", "ندارد", "نه" -> false;
            default -> throw new InvalidDataException("مقدار بله/خیر یا فعال/غیرفعال نامعتبر است: " + raw);
        };
    }

    private static String normalizePhone(String digitsOnly) {
        String clean = digitsOnly.replaceAll("[^0-9]", "");
        // Excel often strips the leading 0 on Iranian mobile numbers (e.g. 9121234567 -> 09121234567).
        if (clean.length() == 10 && clean.startsWith("9")) {
            return "0" + clean;
        }
        return clean;
    }

    private static String normalizeNationalCode(String digitsOnly) {
        String clean = digitsOnly.replaceAll("[^0-9]", "");
        // Excel numeric cells strip 1-2 leading zeros on Iranian national codes (e.g. 12345678 -> 0012345678).
        if (clean.length() >= 8 && clean.length() < 10) {
            return "0".repeat(10 - clean.length()) + clean;
        }
        return clean;
    }

    private static String toAsciiDigits(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch >= '\u06F0' && ch <= '\u06F9') {
                sb.append((char) ('0' + (ch - '\u06F0')));
            } else if (ch >= '\u0660' && ch <= '\u0669') {
                sb.append((char) ('0' + (ch - '\u0660')));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().trim();
    }

    private static String cellText(Row row, int colIndex, DataFormatter formatter) {
        Cell cell = row.getCell(colIndex);
        if (cell == null) {
            return "";
        }
        return formatter.formatCellValue(cell).trim();
    }

    private static boolean isRowBlank(Row row, DataFormatter formatter) {
        for (int c = 0; c < IMPORT_HEADERS.size(); c++) {
            if (!cellText(row, c, formatter).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static String loginTypeLabel(int loginType) {
        return switch (loginType) {
            case 1 -> "فقط داخلی";
            case 2 -> "فقط اکتیو دایرکتوری";
            default -> "هر دو (داخلی / اکتیو دایرکتوری)";
        };
    }

    private static boolean contains(String val, String needle) {
        return val != null && val.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
