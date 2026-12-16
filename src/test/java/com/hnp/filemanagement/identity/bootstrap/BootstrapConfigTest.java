package com.hnp.filemanagement.identity.bootstrap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BootstrapConfigTest {

    private final BootstrapConfig config = new BootstrapConfig();

    @Test
    @DisplayName("runs DataInitializer on prod, local, and prod+local profiles, and skips on dev")
    void runsOnProdAndLocalAndSkipsDev() throws Exception {
        for (String[] profiles : new String[][]{{"prod"}, {"local"}, {"prod", "local"}}) {
            DataInitializer initializer = mock(DataInitializer.class);
            MockEnvironment env = new MockEnvironment();
            env.setActiveProfiles(profiles);
            config.dataInitializerRunner(env, initializer).run();
            verify(initializer).initialize();
        }

        DataInitializer devInitializer = mock(DataInitializer.class);
        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("dev");
        config.dataInitializerRunner(devEnv, devInitializer).run();
        verify(devInitializer, never()).initialize();
    }
}
