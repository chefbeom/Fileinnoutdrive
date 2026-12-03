package com.example.WaffleBear.file.service;

import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.model.FileInfo;
import com.example.WaffleBear.file.model.FileNodeType;
import com.example.WaffleBear.file.model.FileSpaceType;
import com.example.WaffleBear.file.share.ShareRepository;
import com.example.WaffleBear.file.share.model.FileShare;
import com.example.WaffleBear.file.share.model.FileSharePermission;
import com.example.WaffleBear.file.share.model.FileShareStatus;
import com.example.WaffleBear.user.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FileThumbnailQueryServiceTest {

    @Mock
    private FileUpDownloadRepository fileUpDownloadRepository;

    @Mock
    private ShareRepository shareRepository;

    @Mock
    private FileThumbnailService fileThumbnailService;

    private FileThumbnailQueryService queryService;

    @BeforeEach
    void setUp() {
        queryService = new FileThumbnailQueryService(
                fileUpDownloadRepository,
                shareRepository,
                fileThumbnailService
        );
    }

    @Test
    void loadSharedThumbnailFailsClosedWhenPasswordEncoderIsMissing() {
        User owner = User.builder().idx(1L).email("owner@example.com").build();
        User recipient = User.builder().idx(2L).email("recipient@example.com").build();
        FileInfo file = FileInfo.builder()
                .idx(10L)
                .user(owner)
                .nodeType(FileNodeType.FILE)
                .fileOriginName("photo.png")
                .fileFormat("png")
                .fileSavePath("1/photo.png")
                .build();
        FileShare share = FileShare.builder()
                .idx(5L)
                .file(file)
                .owner(owner)
                .recipient(recipient)
                .permission(FileSharePermission.READ)
                .status(FileShareStatus.ACCEPTED)
                .passwordHash("$2a$10$hash")
                .build();

        when(shareRepository.findByFile_IdxAndRecipient_Idx(10L, 2L)).thenReturn(Optional.of(share));

        assertThatThrownBy(() -> queryService.loadSharedThumbnail(2L, 10L, "secret"))
                .isInstanceOf(BaseException.class);
        verifyNoInteractions(fileThumbnailService);
    }

    @Test
    void loadSharedThumbnailRejectsFileInsideHiddenOrVaultFolder() {
        User owner = User.builder().idx(1L).email("owner@example.com").build();
        User recipient = User.builder().idx(2L).email("recipient@example.com").build();
        FileInfo hiddenParent = FileInfo.builder()
                .idx(99L)
                .user(owner)
                .nodeType(FileNodeType.FOLDER)
                .spaceType(FileSpaceType.DRIVE)
                .hiddenFolder(true)
                .build();
        FileInfo file = FileInfo.builder()
                .idx(10L)
                .user(owner)
                .parent(hiddenParent)
                .nodeType(FileNodeType.FILE)
                .spaceType(FileSpaceType.DRIVE)
                .fileOriginName("secret.png")
                .fileFormat("png")
                .fileSavePath("1/secret.png")
                .build();
        FileShare share = FileShare.builder()
                .idx(6L)
                .file(file)
                .owner(owner)
                .recipient(recipient)
                .permission(FileSharePermission.READ)
                .status(FileShareStatus.ACCEPTED)
                .build();

        when(shareRepository.findByFile_IdxAndRecipient_Idx(10L, 2L)).thenReturn(Optional.of(share));

        assertThatThrownBy(() -> queryService.loadSharedThumbnail(2L, 10L))
                .isInstanceOf(BaseException.class);
        verifyNoInteractions(fileThumbnailService);
    }

    @Test
    void loadThumbnailsRunLookupInTransactionBeforeThumbnailGeneration() {
        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        when(txTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
        ReflectionTestUtils.setField(queryService, "transactionTemplate", txTemplate);

        User owner = User.builder().idx(1L).email("owner@example.com").build();
        User recipient = User.builder().idx(2L).email("recipient@example.com").build();
        FileInfo file = FileInfo.builder()
                .idx(10L)
                .user(owner)
                .nodeType(FileNodeType.FILE)
                .spaceType(FileSpaceType.VAULT)
                .fileOriginName("photo.png")
                .fileFormat("png")
                .fileSavePath("1/vault/photo.enc")
                .build();
        FileInfo sharedFile = FileInfo.builder()
                .idx(20L)
                .user(owner)
                .nodeType(FileNodeType.FILE)
                .spaceType(FileSpaceType.DRIVE)
                .fileOriginName("public.png")
                .fileFormat("png")
                .fileSavePath("1/public.png")
                .build();
        FileShare share = FileShare.builder()
                .idx(6L)
                .file(sharedFile)
                .owner(owner)
                .recipient(recipient)
                .permission(FileSharePermission.READ)
                .status(FileShareStatus.ACCEPTED)
                .build();

        when(fileUpDownloadRepository.findByIdxAndUser_Idx(10L, 1L)).thenReturn(Optional.of(file));
        when(shareRepository.findByFile_IdxAndRecipient_Idx(20L, 2L)).thenReturn(Optional.of(share));

        queryService.loadOwnedThumbnail(1L, 10L);
        queryService.loadSharedThumbnail(2L, 20L);

        InOrder inOrder = inOrder(txTemplate, fileThumbnailService);
        inOrder.verify(txTemplate).execute(any());
        inOrder.verify(fileThumbnailService).loadThumbnail(file);
        inOrder.verify(txTemplate).execute(any());
        inOrder.verify(fileThumbnailService).loadThumbnail(sharedFile);
    }
}
