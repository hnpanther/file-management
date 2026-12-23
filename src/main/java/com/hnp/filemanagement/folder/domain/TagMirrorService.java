package com.hnp.filemanagement.folder.domain;

import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The only thing that writes {@code tag} and {@code file_tag} (roadmap 7.2 step 2, 7.3).
 *
 * <p>{@link Propagation#MANDATORY}, so a tag can never be committed for a file that then rolls
 * back, and get-or-create everywhere so that data written behind the services is converged on
 * rather than failed on.
 *
 * <p><b>A file's tags are a function of its folder chain</b>, nothing more: every folder from
 * the top level down to the one it sits in, each as a tag in the group the top-level folder
 * carries. {@link #retag} makes a file's set exactly that, and is called wherever the function's
 * inputs change - an upload, a folder rename, a folder move, a change of a top-level folder's
 * group. {@code FileInfoRepository.findIdsWhoseTagsDisagreeWithTheFolders} is the check that this
 * held.
 *
 * <p>A tag's title is copied when the tag is created and not followed afterwards. Names merge
 * within a group (two folders on one chain both called {@code HSED} are one tag), so "which
 * folder's label wins" has no answer until tags are edited as tags. They merge without case, too -
 * {@code HSED} and {@code hsed} are one tag - as the collation decided it when V2.4 built the
 * tags; the lookup says so itself rather than leaving it to MySQL (issue 86).
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class TagMirrorService {

    private final TagRepository tagRepository;
    private final FileInfoRepository fileInfoRepository;
    private final FolderRepository folderRepository;
    private final Clock clock;

    public TagMirrorService(TagRepository tagRepository, FileInfoRepository fileInfoRepository,
                            FolderRepository folderRepository, Clock clock) {
        this.tagRepository = tagRepository;
        this.fileInfoRepository = fileInfoRepository;
        this.folderRepository = folderRepository;
        this.clock = clock;
    }

    /** Makes this file's tags exactly the ones its folder chain says. */
    public void retag(FileInfo file) {
        Set<Tag> derived = tagsFor(file.getFolder());
        file.getTags().retainAll(derived);
        file.getTags().addAll(derived);
    }

    /**
     * Every file beneath this folder, after a name in the chain changed. The tag with the old name
     * is left where it is: a label nothing carries is not a fault, and another branch may still
     * carry it.
     */
    public void retagFilesUnder(Folder folder) {
        // The files with their folders and tags, the folders of every chain and the group's tags, each read once - a
        // statement per thousand folders - and each folder's set worked out once: a subtree of twenty thousand files
        // (a move, a restore from the recycle bin) is a handful of statements, not several a file, each of which
        // would flush everything the transaction holds.
        List<FileInfo> files = fileInfoRepository.findBySubtreeWithFolderAndTags(folder.getPath());
        if (files.isEmpty()) {
            return;
        }
        Set<Integer> ids = new LinkedHashSet<>();
        for (FileInfo file : files) {
            ids.addAll(FolderService.idsIn(file.getFolder().getPath()));
        }
        List<Integer> all = new ArrayList<>(ids);
        Map<Integer, Folder> byId = new HashMap<>();
        for (int from = 0; from < all.size(); from += BATCH) {
            for (Folder each : folderRepository.findAllById(all.subList(from, Math.min(all.size(), from + BATCH)))) {
                byId.put(each.getId(), each);
            }
        }
        Map<Integer, Map<String, Tag>> tagsByGroup = new HashMap<>();
        Map<Integer, Set<Tag>> byFolder = new HashMap<>();
        for (FileInfo file : files) {
            Folder at = file.getFolder();
            Set<Tag> derived = byFolder.computeIfAbsent(at.getId(),
                    id -> tagsFor(at, FolderService.chainFrom(at.getPath(), byId), tagsByGroup));
            file.getTags().retainAll(derived);
            file.getTags().addAll(derived);
        }
    }

    /** The ids one statement names at most. */
    private static final int BATCH = 1000;

    /** {@link #tagsFor(Folder)} from a chain read already, the group's tags read once into {@code tagsByGroup}. */
    private Set<Tag> tagsFor(Folder folder, List<Folder> chain, Map<Integer, Map<String, Tag>> tagsByGroup) {
        TagGroup group = requireGroup(folder, chain);
        Map<String, Tag> known = tagsByGroup.computeIfAbsent(group.getId(), id -> {
            Map<String, Tag> byName = new HashMap<>();
            for (Tag tag : tagRepository.findAllByGroupId(id)) {
                byName.putIfAbsent(tag.getName().toUpperCase(Locale.ROOT), tag);
            }
            return byName;
        });
        Set<Tag> tags = new LinkedHashSet<>();
        for (Folder each : chain) {
            tags.add(known.computeIfAbsent(each.getName().toUpperCase(Locale.ROOT), name -> newTag(group, each)));
        }
        return tags;
    }

    /** The tags a file in this folder carries: one per folder on the chain, deduplicated by name. */
    public Set<Tag> tagsFor(Folder folder) {
        List<Folder> chain = chainOf(folder);
        TagGroup group = requireGroup(folder, chain);

        // Order matters for a name two levels share: the first to claim it sets the title, and
        // that is the higher level, as in the migration's backfill.
        Set<Tag> tags = new LinkedHashSet<>();
        for (Folder each : chain) {
            tags.add(tagOf(group, each));
        }
        return tags;
    }

    private static TagGroup requireGroup(Folder folder, List<Folder> chain) {
        if (chain.isEmpty()) {
            throw new BusinessException("folder id=" + folder.getId() + " is the root; a file cannot be filed there");
        }
        TagGroup group = chain.getFirst().getTagGroup();
        if (group == null) {
            throw new BusinessException("top-level folder id=" + chain.getFirst().getId()
                    + " has no tag group; the tags of the files beneath it cannot be derived");
        }
        return group;
    }

    /** The folders on this one's path, outermost first, itself last; the root left out. */
    private List<Folder> chainOf(Folder folder) {
        List<Integer> ids = FolderService.idsIn(folder.getPath());
        Map<Integer, Folder> byId = folderRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Folder::getId, Function.identity()));
        return FolderService.chainFrom(folder.getPath(), byId);
    }

    // ------------------------------------------------------------------ get-or-create

    private Tag tagOf(TagGroup group, Folder folder) {
        return tagRepository.findByGroupIdAndNameIgnoreCase(group.getId(), folder.getName())
                .orElseGet(() -> newTag(group, folder));
    }

    private Tag newTag(TagGroup group, Folder folder) {
        tagRepository.insertUnlessThere(group, folder.getName(), folder.getDisplayName(), Instant.now(clock), folder.getCreatedBy());
        return tagRepository.findByGroupIdAndNameIgnoreCase(group.getId(), folder.getName())
                .orElseThrow(() -> new BusinessException("the tag of folder id=" + folder.getId() + " was not made"));
    }
}
