package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.identity.domain.S3SecretCipher;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The one-time code at sign-in as an administrator sets it (roadmap 13.23): the service that sends it, the text, and the
 * switch of the whole installation. <b>The switch is above every person's own</b>: off, nobody is asked for a code, and
 * who was to be asked stays written down for when it is on again.
 *
 * <p><b>It cannot lock everybody out by a typing mistake.</b> It is switched on only after the service took a test
 * message at the address and with the header there are now, and while it is on, neither changes unless the service takes
 * a test message at the new ones first. Past that, {@code filemanagement.auth.otp.suspended} is the operators' way in.
 *
 * <p>Read on every use rather than cached, as {@code AppSettingService} is, and only for a person with a code of their
 * own. Nothing is sent with a transaction open. The header's value is encrypted, shown to nobody, and neither it nor the
 * text is ever logged or written in the action history.
 */
@Service
public class OtpSettingService {

    /** Where the code goes in the text. */
    public static final String CODE = "{code}";

    static final int MAX_MESSAGE = 1000;
    private static final int MAX_URL = 2000;
    private static final int MAX_HEADER_NAME = 100;
    private static final int MAX_HEADER_VALUE = 2000;

    /** What the header's ciphertext is bound to: copied anywhere else, it does not decrypt. */
    private static final String SEALED_FOR = "otp-setting:header";

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * The setting as the page shows it; never the header's value, only whether there is one.
     *
     * @param suspended the operators' emergency switch is on
     * @param people    the enabled accounts that are asked for a code while this is on
     */
    public record View(boolean enabled, boolean suspended, String url, String headerName, boolean headerValueSet,
                       String message, Instant testedAt, long people, boolean secretsKept) {

        /** Whether everything needed to switch it on is there. */
        public boolean ready() {
            return url != null && message != null && testedAt != null;
        }
    }

    /**
     * What the form posts. {@code headerValue} blank keeps the one there is. {@code testPhone} / {@code testEmail}: whom
     * a test goes to, asked only when it is on and the address or the header changes.
     */
    public record Form(String url, String headerName, String headerValue, String message, String testPhone, String testEmail) {

        @Override
        public String toString() {
            return "Form[headerName=" + headerName + "]";
        }
    }

    private final OtpSettingRepository repository;
    private final UserRepository userRepository;
    private final OtpSender sender;
    private final OtpHealth health;
    private final S3SecretCipher cipher;
    private final ActionHistoryService actionHistoryService;
    private final OtpProperties properties;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public OtpSettingService(OtpSettingRepository repository, UserRepository userRepository, OtpSender sender,
                             OtpHealth health, S3SecretCipher cipher, ActionHistoryService actionHistoryService,
                             OtpProperties properties, Clock clock, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.sender = sender;
        this.health = health;
        this.cipher = cipher;
        this.actionHistoryService = actionHistoryService;
        this.properties = properties;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------ asked at sign-in

    /** Whether codes are asked for at all here, now. */
    public boolean active() {
        return !properties.suspended() && repository.findBySingletonTrue().map(OtpSetting::isEnabled).orElse(false);
    }

    /** Whether this person is asked for one: theirs is on, and the installation's is. */
    public boolean asks(UserDetailsImpl user) {
        return user.isOtpEnabled() && active();
    }

    /** Sends this person their code, in the text the administrator wrote. */
    OtpSender.Outcome sendCode(User person, String code) {
        OtpSetting setting = repository.findBySingletonTrue().orElseThrow(() -> new IllegalStateException("no one-time code setting"));
        OtpSender.Target target;
        try {
            target = targetOf(setting.getUrl(), setting.getHeaderName(), setting.getHeaderValue());
        } catch (IllegalStateException e) {
            // Another master key than the one it was encrypted under.
            return health.record(new OtpSender.Outcome(false, null, "the header's value does not decrypt with this master key"));
        }
        return health.record(sender.send(target, messageTo(person.getPhoneNumber(), person.getEmail(),
                String.valueOf(person.getPersonelCode()), setting.getMessage(), code)));
    }

    // ------------------------------------------------------------------ the page's

    @Transactional(readOnly = true)
    public View view() {
        OtpSetting setting = repository.findBySingletonTrue().orElseGet(OtpSetting::new);
        return new View(setting.isEnabled(), properties.suspended(), setting.getUrl(), setting.getHeaderName(),
                setting.getHeaderValue() != null, setting.getMessage(), setting.getTestedAt(),
                userRepository.countByOtpEnabledTrueAndEnabled(1), cipher.configured());
    }

    /**
     * Saves the address, the header and the text. While it is on, a new address or header is saved only once the service
     * has taken a test message there.
     */
    public void save(Form form, int principalId) {
        String url = requireUrl(form.url());
        String message = requireMessage(form.message());
        OtpSetting before = repository.findBySingletonTrue().orElseGet(OtpSetting::new);
        Header header = headerOf(form, before);
        boolean changed = !Objects.equals(url, before.getUrl()) || header.changed();

        Instant testedAt = changed ? null : before.getTestedAt();
        if (before.isEnabled() && changed) {
            OtpSender.Outcome outcome = sender.send(targetOf(url, header.name(), header.sealed()),
                    testTo(form.testPhone(), form.testEmail(), message, principalId));
            if (!outcome.sent()) {
                throw notDelivered(outcome, "otp.settings.invalid.changeNotDelivered");
            }
            testedAt = Instant.now(clock);
        }
        Instant tested = testedAt;
        transaction.executeWithoutResult(status -> {
            OtpSetting setting = requireSame(before);
            setting.setUrl(url);
            setting.setHeaderName(header.name());
            setting.setHeaderValue(header.sealed());
            setting.setMessage(message);
            setting.setTestedAt(tested);
            write(setting, principalId, "UPDATE one-time code setting" + (changed ? " (address or header changed)" : " (text)"));
        });
    }

    /** Sends a test message, as a sign-in would, to this number and address; accepted, it may be switched on. */
    public void test(String phone, String email, int principalId) {
        OtpSetting setting = repository.findBySingletonTrue().orElseGet(OtpSetting::new);
        if (setting.getUrl() == null || setting.getMessage() == null) {
            throw new InvalidDataException("the one-time code setting is not complete", "otp.settings.invalid.incomplete");
        }
        OtpSender.Outcome outcome = sender.send(targetOf(setting.getUrl(), setting.getHeaderName(), setting.getHeaderValue()),
                testTo(phone, email, setting.getMessage(), principalId));
        if (!outcome.sent()) {
            throw notDelivered(outcome, "otp.settings.invalid.notDelivered");
        }
        health.record(outcome);
        transaction.executeWithoutResult(status -> {
            OtpSetting tested = requireSame(setting);
            tested.setTestedAt(Instant.now(clock));
            write(tested, principalId, "TEST one-time code setting: accepted");
        });
    }

    /** The switch. On asks a complete setting whose test was accepted; off, everybody signs in by password alone. */
    @Transactional
    public void setEnabled(boolean enabled, int principalId) {
        OtpSetting setting = repository.findBySingletonTrue().orElseGet(OtpSetting::new);
        if (setting.isEnabled() == enabled) {
            return;
        }
        if (enabled && (setting.getUrl() == null || setting.getMessage() == null)) {
            throw new InvalidDataException("the one-time code setting is not complete", "otp.settings.invalid.incomplete");
        }
        if (enabled && setting.getTestedAt() == null) {
            throw new InvalidDataException("the one-time code setting was not tested", "otp.settings.invalid.untested");
        }
        setting.setEnabled(enabled);
        write(setting, principalId, (enabled ? "ENABLE" : "DISABLE") + " one-time codes at sign-in ("
                + userRepository.countByOtpEnabledTrueAndEnabled(1) + " people)");
    }

    // ------------------------------------------------------------------ internals

    /** A header as it will be stored: both null for none. */
    private record Header(String name, String sealed, boolean changed) {

        @Override
        public String toString() {
            return "Header[" + name + "]";
        }
    }

    private Header headerOf(Form form, OtpSetting before) {
        String name = form.headerName() == null ? "" : form.headerName().strip();
        String value = form.headerValue() == null ? "" : form.headerValue().strip();
        if (name.isEmpty()) {
            if (!value.isEmpty()) {
                throw new InvalidDataException("a header value without its name", "otp.settings.invalid.header");
            }
            return new Header(null, null, before.getHeaderName() != null);
        }
        if (value.isEmpty()) {
            // The value there is belongs to the name there is: another name asks for its own.
            if (before.getHeaderValue() == null || !name.equalsIgnoreCase(before.getHeaderName())) {
                throw new InvalidDataException("a header without its value", "otp.settings.invalid.headerValue");
            }
            return new Header(name, before.getHeaderValue(), false);
        }
        if (name.length() > MAX_HEADER_NAME || value.length() > MAX_HEADER_VALUE || !OtpSender.sendable(name, value)) {
            throw new InvalidDataException("a header that cannot be sent", "otp.settings.invalid.header");
        }
        if (!cipher.configured()) {
            throw new InvalidDataException("no master key to encrypt the header's value under", "otp.settings.invalid.noKey");
        }
        return new Header(name, cipher.encrypt(value, SEALED_FOR), true);
    }

    private OtpSender.Target targetOf(String url, String headerName, String sealed) {
        return new OtpSender.Target(url, headerName, sealed == null ? null : cipher.decrypt(sealed, SEALED_FOR));
    }

    private OtpSender.Message testTo(String phone, String email, String text, int principalId) {
        String toPhone = UserContacts.phone(phone);
        String toEmail = UserContacts.email(email);
        if (toPhone == null && toEmail == null) {
            throw new InvalidDataException("a test needs a number or an address", "otp.settings.invalid.testRecipient");
        }
        String personelCode = userRepository.findById(principalId).map(User::getPersonelCode).map(String::valueOf).orElse(null);
        return messageTo(toPhone, toEmail, personelCode, text,
                String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000)));
    }

    private static OtpSender.Message messageTo(String phone, String email, String personelCode, String text, String code) {
        return new OtpSender.Message(phone, email, personelCode, text.replace(CODE, code));
    }

    /** The row to write, if it is still as it was read before anything was sent. */
    private OtpSetting requireSame(OtpSetting read) {
        OtpSetting now = repository.findBySingletonTrue().orElseGet(OtpSetting::new);
        boolean same = Objects.equals(now.getUrl(), read.getUrl()) && Objects.equals(now.getHeaderName(), read.getHeaderName())
                && Objects.equals(now.getHeaderValue(), read.getHeaderValue()) && now.isEnabled() == read.isEnabled();
        if (!same) {
            throw new InvalidDataException("the one-time code setting was changed meanwhile", "otp.settings.invalid.changedMeanwhile");
        }
        return now;
    }

    private void write(OtpSetting setting, int principalId, String what) {
        setting.setUpdatedBy(userRepository.getReferenceById(principalId));
        OtpSetting saved = repository.save(setting);
        actionHistoryService.saveActionHistory(EntityEnum.OtpSetting, saved.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE OTP_SETTING", what);
    }

    private static String requireUrl(String url) {
        String stripped = url == null ? "" : url.strip();
        try {
            OtpSender.requireAddress(stripped);
        } catch (IllegalArgumentException e) {
            throw new InvalidDataException("not an http or https address", "otp.settings.invalid.url");
        }
        if (stripped.length() > MAX_URL) {
            throw new InvalidDataException("the address is too long", "otp.settings.invalid.url");
        }
        return stripped;
    }

    private static String requireMessage(String message) {
        String text = message == null ? "" : message.replace("\r\n", "\n").strip();
        if (!text.contains(CODE) || text.length() > MAX_MESSAGE || text.indexOf('\u0000') >= 0) {
            throw new InvalidDataException("the text is at most " + MAX_MESSAGE + " characters and holds " + CODE,
                    "otp.settings.invalid.message", MAX_MESSAGE);
        }
        return text;
    }

    private static InvalidDataException notDelivered(OtpSender.Outcome outcome, String messageCode) {
        return new InvalidDataException("the service did not take the test message: " + outcome.error(), messageCode,
                Optional.ofNullable(outcome.error()).orElse(""));
    }
}
