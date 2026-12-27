package com.hnp.filemanagement.identity.otp;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface OtpSettingRepository extends JpaRepository<OtpSetting, Integer> {

    Optional<OtpSetting> findBySingletonTrue();
}
