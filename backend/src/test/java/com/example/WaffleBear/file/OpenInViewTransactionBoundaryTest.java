package com.example.WaffleBear.file;

import com.example.WaffleBear.chat.ChatRoomService;
import com.example.WaffleBear.file.manage.dto.FileManageDto;
import com.example.WaffleBear.file.service.FileStorageSummaryService;
import com.example.WaffleBear.file.service.FileUpDownloadMinioService;
import com.example.WaffleBear.file.share.ShareService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OpenInViewTransactionBoundaryTest {

    @Test
    void fileAndFolderOperationsDeclareTransactionalBoundaries() throws NoSuchMethodException {
        assertTransactional(FileUpDownloadMinioService.class, false, "createFolder", Long.class, FileManageDto.FolderReq.class);
        assertTransactional(FileUpDownloadMinioService.class, false, "moveToTrash", Long.class, Long.class);
        assertTransactional(FileUpDownloadMinioService.class, false, "restoreFromTrash", Long.class, Long.class);
        assertTransactional(FileUpDownloadMinioService.class, false, "restoreFilesFromTrash", Long.class, List.class);
        assertTransactional(FileUpDownloadMinioService.class, false, "renameFolder", Long.class, Long.class, String.class);
        assertTransactional(FileUpDownloadMinioService.class, true, "getFolderProperties", Long.class, Long.class);
        assertTransactional(FileUpDownloadMinioService.class, false, "setLockedFiles", Long.class, List.class, boolean.class);
    }

    @Test
    void shareAndSummaryAndChatListOperationsDeclareTransactionalBoundaries() throws NoSuchMethodException {
        assertTransactional(ShareService.class, false, "shareFiles", Long.class, List.class, String.class, String.class);
        assertTransactional(ShareService.class, false, "shareFiles", Long.class, List.class, String.class, String.class, List.class);
        assertTransactional(ShareService.class, false, "shareFiles", Long.class, List.class, String.class, String.class, List.class, LocalDateTime.class, Integer.class);
        assertTransactional(ShareService.class, false, "shareFiles", Long.class, List.class, String.class, String.class, List.class, LocalDateTime.class, Integer.class, String.class);
        assertTransactional(ShareService.class, false, "shareFilesToUsers", Long.class, List.class, Collection.class, String.class);
        assertTransactional(ShareService.class, false, "shareFilesToUsers", Long.class, List.class, Collection.class, String.class, LocalDateTime.class, Integer.class);
        assertTransactional(ShareService.class, false, "shareFilesToUsers", Long.class, List.class, Collection.class, String.class, LocalDateTime.class, Integer.class, String.class);
        assertTransactional(ShareService.class, false, "cancelShare", Long.class, List.class, String.class);
        assertTransactional(ShareService.class, false, "cancelAllShares", Long.class, List.class);
        assertTransactional(ShareService.class, false, "acceptSharedFile", Long.class, Long.class);
        assertTransactional(ShareService.class, false, "rejectSharedFile", Long.class, Long.class);

        assertTransactional(FileStorageSummaryService.class, true, "getStorageSummary", Long.class);
        assertTransactional(ChatRoomService.class, true, "list", int.class, int.class, Long.class);
    }

    private void assertTransactional(Class<?> targetClass, boolean expectedReadOnly, String methodName, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = targetClass.getMethod(methodName, parameterTypes);
        Transactional annotation = method.getAnnotation(Transactional.class);
        assertThat(annotation)
                .as("%s.%s should declare @Transactional", targetClass.getSimpleName(), methodName)
                .isNotNull();
        assertThat(annotation.readOnly())
                .as("%s.%s readOnly flag", targetClass.getSimpleName(), methodName)
                .isEqualTo(expectedReadOnly);
    }
}
