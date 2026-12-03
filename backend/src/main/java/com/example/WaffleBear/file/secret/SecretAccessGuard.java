package com.example.WaffleBear.file.secret;

import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.common.model.BaseResponseStatus;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.model.FileInfo;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.hibernate.proxy.HibernateProxy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashSet;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class SecretAccessGuard {

    private final SecretTokenService secretTokenService;
    private final SecretRequestContext secretRequestContext;

    @Autowired(required = false)
    private FileUpDownloadRepository fileUpDownloadRepository;

    public boolean hasValidVaultToken(Long userIdx) {
        if (userIdx == null || userIdx <= 0) {
            return false;
        }
        return secretTokenService.isValidVaultToken(userIdx, secretRequestContext.getVaultToken());
    }

    public void requireVaultUnlocked(Long userIdx) {
        if (!hasValidVaultToken(userIdx)) {
            throw BaseException.from(BaseResponseStatus.VAULT_UNLOCK_REQUIRED);
        }
    }

    public Set<Long> getUnlockedFolderIds(Long userIdx) {
        return secretTokenService.extractUnlockedFolderIds(userIdx, secretRequestContext.getFolderTokens());
    }

    public boolean isFolderUnlocked(Long userIdx, FileInfo folder) {
        FileInfo resolvedFolder = resolveAccessibleNode(folder);
        if (resolvedFolder == null) {
            return true;
        }
        if (resolvedFolder.isVaultSpace() && !hasValidVaultToken(userIdx)) {
            return false;
        }
        Set<Long> unlockedIds = getUnlockedFolderIds(userIdx);
        return areAllPinAncestorsUnlocked(resolvedFolder, unlockedIds);
    }

    public void assertNodeAccess(Long userIdx, FileInfo node, boolean allowRevealedHidden) {
        if (node == null) {
            return;
        }

        Set<Long> unlockedIds = getUnlockedFolderIds(userIdx);
        FileInfo cursor = node;
        Set<Long> visited = new HashSet<>();

        while (cursor != null) {
            cursor = resolveAccessibleNode(cursor);
            if (cursor == null) {
                break;
            }
            Long idx = cursor.getIdx();
            if (idx != null && !visited.add(idx)) {
                break;
            }
            if (cursor.isVaultSpace()) {
                requireVaultUnlocked(userIdx);
            }
            if (cursor.isHiddenFolder()) {
                if (!allowRevealedHidden) {
                    throw BaseException.from(BaseResponseStatus.SECRET_FOLDER_UNLOCK_REQUIRED);
                }
                if (cursor.isFolderPinEnabled() && (idx == null || !unlockedIds.contains(idx))) {
                    throw BaseException.from(BaseResponseStatus.SECRET_FOLDER_UNLOCK_REQUIRED);
                }
            }
            cursor = cursor.getParent();
        }
    }

    private boolean areAllPinAncestorsUnlocked(FileInfo node, Set<Long> unlockedIds) {
        FileInfo cursor = node;
        Set<Long> visited = new HashSet<>();
        while (cursor != null) {
            cursor = resolveAccessibleNode(cursor);
            if (cursor == null) {
                break;
            }
            Long idx = cursor.getIdx();
            if (idx != null && !visited.add(idx)) {
                break;
            }
            if (cursor.isHiddenFolder()
                    && cursor.isFolderPinEnabled()
                    && (idx == null || !unlockedIds.contains(idx))) {
                return false;
            }
            cursor = cursor.getParent();
        }
        return true;
    }

    private FileInfo resolveAccessibleNode(FileInfo node) {
        if (node == null) {
            return null;
        }
        boolean uninitialized = !Hibernate.isInitialized(node);
        if (!uninitialized && node instanceof HibernateProxy proxy) {
            var initializer = proxy.getHibernateLazyInitializer();
            uninitialized = initializer != null && initializer.isUninitialized();
        }
        if (uninitialized
                && !TransactionSynchronizationManager.isActualTransactionActive()
                && fileUpDownloadRepository != null) {
            Long proxyIdx = extractNodeIdxWithoutInit(node);
            if (proxyIdx != null && proxyIdx > 0L) {
                return fileUpDownloadRepository.findById(proxyIdx).orElse(null);
            }
            return null;
        }
        return node;
    }

    private Long extractNodeIdxWithoutInit(FileInfo node) {
        if (node instanceof HibernateProxy proxy) {
            Object identifier = proxy.getHibernateLazyInitializer().getIdentifier();
            if (identifier instanceof Long id) {
                return id;
            }
        }
        return node.getIdx();
    }
}
