package com.example.WaffleBear.file.service;

import com.example.WaffleBear.file.dto.FileCommonDto;
import com.example.WaffleBear.file.model.FileInfo;
import com.example.WaffleBear.file.model.FileNodeType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FileMetadataHelper {

    private FileMetadataHelper() {
    }

    static FileCommonDto.FileListItemRes toFileListItemMetadata(FileInfo entity) {
        return toFileListItemMetadata(
                entity,
                null,
                entity != null && entity.isVaultSpace(),
                entity != null && entity.isTrashed()
        );
    }

    static FileCommonDto.FileListItemRes toFileListItemMetadata(
            FileInfo entity,
            Map<Long, FileInfo> folderMap,
            boolean vaultMode,
            boolean trashedOnly
    ) {
        FileNodeType nodeType = FileTreeRules.resolveNodeType(entity);

        return FileCommonDto.FileListItemRes.builder()
                .idx(entity.getIdx())
                .fileOriginName(entity.getFileOriginName())
                .fileSaveName(entity.getFileSaveName())
                .fileSavePath(entity.getFileSavePath())
                .fileFormat(entity.getFileFormat())
                .fileSize(entity.getFileSize())
                .nodeType(nodeType.name())
                .parentId(entity.getParent() != null ? entity.getParent().getIdx() : null)
                .vaultOriginParentId(entity.getVaultOriginParentId())
                .lockedFile(entity.isLockedFile())
                .sharedFile(entity.isSharedFile())
                .favorite(entity.isFavorite())
                .trashed(entity.isTrashed())
                .spaceType(entity.resolveSpaceType().name())
                .encrypted(entity.isEncrypted())
                .encryptionMode(entity.resolveEncryptionMode().name())
                .hiddenFolder(entity.isHiddenFolder())
                .pinEnabled(entity.isFolderPinEnabled())
                .pinRegistered(entity.hasFolderPin())
                .deletedAt(entity.getDeletedAt())
                .uploadDate(entity.getUploadDate())
                .lastModifyDate(entity.getLastModifyDate())
                .locationPath(resolveLocationPath(entity, folderMap, vaultMode, trashedOnly))
                .build();
    }

    static String resolveLocationPath(
            FileInfo entity,
            Map<Long, FileInfo> folderMap,
            boolean vaultMode,
            boolean trashedOnly
    ) {
        String rootLabel = (vaultMode && trashedOnly)
                ? "비밀 휴지통"
                : (vaultMode ? "비밀 폴더" : "홈");
        if (entity == null || entity.getParent() == null) {
            return rootLabel;
        }
        Map<Long, FileInfo> resolvedMap = folderMap != null ? folderMap : Map.of();
        List<String> segments = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        FileInfo current = entity.getParent();
        if (current.getIdx() != null) {
            current = resolvedMap.getOrDefault(current.getIdx(), current);
        }
        while (current != null && visited.add(current.getIdx())) {
            String folderName = current.getFileOriginName();
            if (folderName != null && !folderName.isBlank()) {
                segments.add(folderName);
            }
            FileInfo nextParent = current.getParent();
            current = nextParent != null && nextParent.getIdx() != null
                    ? resolvedMap.getOrDefault(nextParent.getIdx(), nextParent)
                    : nextParent;
        }
        Collections.reverse(segments);
        if (segments.isEmpty()) {
            return rootLabel;
        }
        return rootLabel + " / " + String.join(" / ", segments);
    }
}
