package com.example.WaffleBear.storageshare.service;

import com.example.WaffleBear.file.model.FileInfo;
import com.example.WaffleBear.storageshare.model.SharedStorage;
import com.example.WaffleBear.storageshare.model.SharedStorageApproval;
import com.example.WaffleBear.storageshare.model.SharedStorageApprovalVote;
import com.example.WaffleBear.storageshare.model.SharedStorageMember;
import com.example.WaffleBear.storageshare.model.SharedStorageNode;
import com.example.WaffleBear.storageshare.model.StorageShareEnums.MemberRole;
import com.example.WaffleBear.storageshare.model.StorageShareEnums.MemberStatus;
import com.example.WaffleBear.storageshare.model.dto.StorageShareDto;
import com.example.WaffleBear.user.model.User;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.example.WaffleBear.storageshare.service.SharedStorageRules.displayName;

final class SharedStorageMapper {

    private SharedStorageMapper() {
    }

    static List<StorageShareDto.ApprovalRes> toApprovalResList(
            Long storageIdx,
            Long viewerUserIdx,
            int activeMemberCount,
            List<SharedStorageApproval> approvals,
            Map<Long, List<SharedStorageApprovalVote>> votesByApproval
    ) {
        List<StorageShareDto.ApprovalRes> result = new ArrayList<>();
        for (SharedStorageApproval approval : approvals) {
            List<SharedStorageApprovalVote> votes = votesByApproval.getOrDefault(approval.getIdx(), List.of());
            int approvedCount = (int) votes.stream().filter(SharedStorageApprovalVote::isApproved).count();
            Boolean myVote = votes.stream()
                    .filter(v -> v.getVoter() != null && Objects.equals(v.getVoter().getIdx(), viewerUserIdx))
                    .map(SharedStorageApprovalVote::isApproved)
                    .findFirst()
                    .orElse(null);

            List<StorageShareDto.VoteRes> voteDtos = votes.stream()
                    .map(v -> StorageShareDto.VoteRes.builder()
                            .voterIdx(v.getVoter() != null ? v.getVoter().getIdx() : null)
                            .voterName(displayName(v.getVoter()))
                            .voterEmail(v.getVoter() != null ? v.getVoter().getEmail() : null)
                            .approved(v.isApproved())
                            .votedAt(v.getVotedAt())
                            .build())
                    .toList();

            User reqUser = approval.getRequester();
            result.add(StorageShareDto.ApprovalRes.builder()
                    .approvalIdx(approval.getIdx())
                    .storageIdx(storageIdx)
                    .approvalType(approval.getApprovalType().name())
                    .status(approval.getStatus().name())
                    .requesterIdx(reqUser != null ? reqUser.getIdx() : null)
                    .requesterName(displayName(reqUser))
                    .requesterEmail(reqUser != null ? reqUser.getEmail() : null)
                    .targetNodeIdx(approval.getTargetNodeIdx())
                    .targetLabel(approval.getTargetLabel())
                    .targetUserIdx(approval.getTargetUserIdx())
                    .reason(approval.getReason())
                    .resultMessage(approval.getResultMessage())
                    .requiredVoteCount(activeMemberCount)
                    .approvedVoteCount(approvedCount)
                    .myVote(myVote)
                    .createdAt(approval.getCreatedAt())
                    .expiresAt(approval.getExpiresAt())
                    .resolvedAt(approval.getResolvedAt())
                    .votes(voteDtos)
                    .build());
        }
        return result;
    }

    static StorageShareDto.SharedStorageSummaryRes toSummaryRes(
            SharedStorage storage,
            SharedStorageMember myMembership,
            long totalCapacityBytes,
            long usedBytes,
            int activeMemberCount,
            int pendingApprovalCount,
            FileInfo driveFolder
    ) {
        Long storageIdx = storage.getIdx();
        long remainingBytes = Math.max(0L, totalCapacityBytes - usedBytes);
        int usagePercent = totalCapacityBytes > 0L
                ? (int) Math.min(100, Math.round((usedBytes * 100.0) / totalCapacityBytes))
                : 0;

        User creator = storage.getCreator();
        Long driveFolderIdx = driveFolder != null ? driveFolder.getIdx() : null;
        Long parentFolderId = driveFolder != null && driveFolder.getParent() != null
                ? driveFolder.getParent().getIdx()
                : null;
        return StorageShareDto.SharedStorageSummaryRes.builder()
                .storageIdx(storageIdx)
                .name(storage.getName())
                .description(storage.getDescription())
                .status(storage.getStatus().name())
                .creatorIdx(creator != null ? creator.getIdx() : null)
                .creatorName(displayName(creator))
                .creatorEmail(creator != null ? creator.getEmail() : null)
                .myRole(myMembership != null && myMembership.getRole() != null ? myMembership.getRole().name() : MemberRole.MEMBER.name())
                .myStatus(myMembership != null && myMembership.getStatus() != null ? myMembership.getStatus().name() : MemberStatus.INVITED.name())
                .myContributionBytes(myMembership != null ? myMembership.safeContributionBytes() : 0L)
                .myProposedContributionBytes(
                        myMembership != null && myMembership.getProposedContributionBytes() != null
                                ? Math.max(0L, myMembership.getProposedContributionBytes())
                                : 0L
                )
                .totalCapacityBytes(totalCapacityBytes)
                .usedBytes(usedBytes)
                .remainingBytes(remainingBytes)
                .usagePercent(usagePercent)
                .activeMemberCount(activeMemberCount)
                .pendingApprovalCount(pendingApprovalCount)
                .driveFolderIdx(driveFolderIdx)
                .parentFolderId(parentFolderId)
                .createdAt(storage.getCreatedAt())
                .trashedAt(storage.getTrashedAt())
                .purgeAt(storage.getPurgeAt())
                .build();
    }

    static StorageShareDto.MemberRes toMemberRes(SharedStorageMember member) {
        User u = member.getUser();
        return StorageShareDto.MemberRes.builder()
                .memberIdx(member.getIdx())
                .userIdx(u != null ? u.getIdx() : null)
                .userName(displayName(u))
                .userEmail(u != null ? u.getEmail() : null)
                .role(member.getRole().name())
                .status(member.getStatus().name())
                .contributionBytes(member.safeContributionBytes())
                .proposedContributionBytes(member.getProposedContributionBytes() != null ? Math.max(0L, member.getProposedContributionBytes()) : 0L)
                .createdAt(member.getCreatedAt())
                .joinedAt(member.getJoinedAt())
                .build();
    }

    static StorageShareDto.NodeRes toNodeRes(SharedStorageNode node) {
        User uploader = node.getUploader();
        return StorageShareDto.NodeRes.builder()
                .idx(node.getIdx())
                .storageIdx(node.getStorage() != null ? node.getStorage().getIdx() : null)
                .parentIdx(node.getParent() != null ? node.getParent().getIdx() : null)
                .nodeType(node.getNodeType().name().toLowerCase(Locale.ROOT))
                .name(node.getName())
                .fileFormat(node.getFileFormat())
                .fileSize(node.safeFileSize())
                .uploaderIdx(uploader != null ? uploader.getIdx() : null)
                .uploaderName(displayName(uploader))
                .uploaderEmail(uploader != null ? uploader.getEmail() : null)
                .createdAt(node.getCreatedAt())
                .updatedAt(node.getUpdatedAt())
                .build();
    }
}
