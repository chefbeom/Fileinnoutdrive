package com.example.WaffleBear.file.secret;

import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.common.model.BaseResponseStatus;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.model.FileInfo;
import com.example.WaffleBear.file.model.FileNodeType;
import com.example.WaffleBear.file.model.FileSpaceType;
import com.example.WaffleBear.user.model.User;
import org.hibernate.LazyInitializationException;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.proxy.LazyInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

@ExtendWith(MockitoExtension.class)
class SecretAccessGuardTest {

    @Mock
    private FileUpDownloadRepository fileUpDownloadRepository;

    private SecretTokenService secretTokenService;
    private SecretRequestContext secretRequestContext;
    private SecretAccessGuard guard;

    @BeforeEach
    void setUp() {
        secretTokenService = new SecretTokenService("test-secret-key-for-guard-unit-tests-123456");
        secretRequestContext = new SecretRequestContext();
        guard = new SecretAccessGuard(secretTokenService, secretRequestContext);
        ReflectionTestUtils.setField(guard, "fileUpDownloadRepository", fileUpDownloadRepository);
    }

    @AfterEach
    void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void assertNodeAccessResolvesUninitializedParentProxyInsteadOfThrowingLazyInitializationException() {
        User owner = User.builder().idx(1L).build();
        FileInfo resolvedParent = FileInfo.builder()
                .idx(605L)
                .user(owner)
                .nodeType(FileNodeType.FOLDER)
                .spaceType(FileSpaceType.VAULT)
                .hiddenFolder(false)
                .folderPinEnabled(false)
                .fileOriginName("vault-folder")
                .build();

        LazyInitializer lazyInitializer = mock(LazyInitializer.class);
        lenient().when(lazyInitializer.isUninitialized()).thenReturn(true);
        lenient().when(lazyInitializer.getIdentifier()).thenReturn(605L);

        FileInfo parentProxy = mock(FileInfo.class, withSettings().extraInterfaces(HibernateProxy.class));
        lenient().when(((HibernateProxy) parentProxy).asHibernateProxy()).thenReturn((HibernateProxy) parentProxy);
        lenient().when(((HibernateProxy) parentProxy).getHibernateLazyInitializer()).thenReturn(lazyInitializer);
        lenient().when(parentProxy.isVaultSpace()).thenThrow(new LazyInitializationException("no Session"));
        lenient().when(parentProxy.isHiddenFolder()).thenThrow(new LazyInitializationException("no Session"));

        FileInfo child = FileInfo.builder()
                .idx(610L)
                .user(owner)
                .parent(parentProxy)
                .nodeType(FileNodeType.FILE)
                .spaceType(FileSpaceType.DRIVE)
                .fileOriginName("secret.mp4")
                .build();

        when(fileUpDownloadRepository.findById(605L)).thenReturn(Optional.of(resolvedParent));

        assertThatThrownBy(() -> guard.assertNodeAccess(1L, child, true))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getStatus())
                .isEqualTo(BaseResponseStatus.VAULT_UNLOCK_REQUIRED);

        String vaultToken = secretTokenService.createVaultUnlockToken(1L);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(SecretRequestContext.HEADER_VAULT_TOKEN, vaultToken);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThatCode(() -> guard.assertNodeAccess(1L, child, true))
                .doesNotThrowAnyException();

        verify(fileUpDownloadRepository, org.mockito.Mockito.times(2)).findById(605L);
    }
}
