package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map

/**
 * A walk by paths, as [PathReach] has it, that holds a folder open as [HeldReach] does once something there is refused
 * as too long, where [WalkLookups.pastLimit] can. Everything it reaches by its path stays there. What cannot be reached
 * the other way either keeps the refusal it had.
 */
internal class PathThenHeldReach(
    private val root: Path,
    private val lookups: WalkLookups,
    private val excluded: Set<Path>,
) : WalkReach {
    private val byPath = PathReach(root, lookups, excluded)

    /** Where the root is by its path, or null where its real path is too long, so the whole walk is held. */
    private var rootPlace: Path? = null
    private val held: HeldReach? by lazy(LazyThreadSafetyMode.NONE, ::heldTellingTheSame)

    /** Where the last link followed in a held folder led, which was not spelled as listed there. */
    private var ledHeld: Path? = null

    override fun root(): Result<WalkFolder, FileError> {
        val folder = byPath.root()
        if (folder.isTooLong()) return held?.root() ?: folder
        return folder.map {
            rootPlace = it.place
            EitherFolder(root, it)
        }
    }

    override fun open(
        folder: WalkEntry.Folder,
        place: Path,
        viaLink: Boolean,
    ): FolderOpening {
        if (isHeldAt(place)) return held?.open(folder, place, viaLink) ?: byPath.open(folder, place, viaLink)
        val opening = byPath.open(folder, place, viaLink)
        val tooLong = when (opening) {
            is FolderOpening.Open -> opening.folder.list().isTooLong()
            is FolderOpening.Failed -> opening.error.isTooLong()
            is FolderOpening.Skipped -> false
        }
        if (tooLong) held?.let { return it.open(folder, place, viaLink) }
        return opening.either(folder.path)
    }

    override fun openAgain(
        walked: Path,
        place: Path,
    ): FolderOpening {
        if (isHeldAt(place)) held?.let { return it.openAgain(walked, place) }
        return byPath.openAgain(walked, place).either(walked)
    }

    private fun FolderOpening.either(walked: Path): FolderOpening =
        if (this is FolderOpening.Open) FolderOpening.Open(EitherFolder(walked, folder)) else this

    override fun asListed(place: Path): Result<Path, FileError.LookupError> {
        val isHeld = rootPlace == null || place == ledHeld
        return if (isHeld) held?.asListed(place) ?: byPath.asListed(place) else byPath.asListed(place)
    }

    override fun openFile(file: SeenFile): Result<FileSource, FileError> {
        if (rootPlace == null) held?.let { return it.openFile(file) }
        val opened = byPath.openFile(file)
        return if (opened.isTooLong()) held?.openFile(file) ?: opened else opened
    }

    /** Whether nothing at [place] can be reached by its path, whose own length passes the limit. */
    private fun isHeldAt(place: Path): Boolean = rootPlace == null || place.encodedBytes().size >= PATH_MAX_BYTES

    /**
     * The walk of folders held open, or null where there is none or where it tells the root or a folder on the way to
     * an [excluded] one by another path than this walk has. A link could then lead past what is excluded or out of the
     * root unseen, so what is too long stays refused.
     */
    private fun heldTellingTheSame(): HeldReach? {
        val past = lookups.pastLimitFor(root) ?: return null
        val reach = HeldReach(root, past, excluded)
        val place = reach.root().getOrElse { return null }.use { it.place }
        val sameRoot = rootPlace.let { it == null || it.inOneForm() == place.inOneForm() }
        return reach.takeIf { sameRoot && excluded.all { past.tellsAs(it) } }
    }

    /** A folder walked as [walked], held open once a lookup in it [byPath] is refused as too long. */
    private inner class EitherFolder(
        private val walked: Path,
        private val byPath: WalkFolder,
    ) : WalkFolder {
        private var heldHere: WalkFolder? = null

        override val place: Path = byPath.place

        override fun list(): Result<List<Path>, FileError> {
            val listed = byPath.list()
            return if (listed.isTooLong()) heldFor(walked)?.list() ?: listed else listed
        }

        override fun own(entry: Path): Result<FileInfo, FileError.LookupError> {
            heldHere?.let { return it.own(entry) }
            val own = byPath.own(entry)
            return if (own.isTooLong()) heldFor(entry)?.own(entry) ?: own else own
        }

        override fun linkTarget(entry: Path): Path {
            heldHere?.let { return it.linkTarget(entry) }
            return try {
                byPath.linkTarget(entry)
            } catch (e: Exception) {
                if (e.ioCause() != SystemCause.NameTooLong) throw e
                (heldFor(entry) ?: throw e).linkTarget(entry)
            }
        }

        override fun follow(
            entry: Path,
            placeFiles: Boolean,
        ): Followed {
            heldHere?.let { return it.followed(entry, placeFiles) }
            val followed = byPath.follow(entry, placeFiles)
            val tooLong = when (followed) {
                is Followed.Led -> followed.unplaced?.isTooLong() == true
                is Followed.Failed -> followed.error.isTooLong()
                Followed.Dangling, Followed.Changed -> false
            }
            return if (tooLong) heldFor(entry)?.followed(entry, placeFiles) ?: followed else followed
        }

        private fun WalkFolder.followed(
            entry: Path,
            placeFiles: Boolean,
        ): Followed = follow(entry, placeFiles).also { ledHeld = (it as? Followed.Led)?.place }

        override fun becameLink(entry: Path): Boolean = (heldHere ?: byPath).becameLink(entry)

        /** This folder held open from now on, to look at [entry], or null where it cannot be. */
        private fun heldFor(entry: Path): WalkFolder? {
            if (entry.encodedBytes().size >= PATH_MAX_BYTES) return null
            val opening = held?.openAgain(walked, place)
            return (opening as? FolderOpening.Open)?.folder?.also { heldHere = it }
        }

        override fun close() {
            heldHere?.close()
        }
    }
}

/** Whether these lookups, which hold folders, tell the folder at [place], if one is there, and the one above so too. */
private fun WalkLookups.tellsAs(place: Path): Boolean {
    val places = Places(::openFolder)
    val told = { folder: Path ->
        places.open(folder, toList = false).use { places.of(it) }.inOneForm() == folder.inOneForm()
    }
    val isTold = try {
        told(place)
    } catch (e: Exception) {
        // What is no folder, or may not be opened, has the name its folder lists.
        e.meansReplaced() || e.ioCause() == SystemCause.NotFound || e.ioCause() == SystemCause.Denied
    }
    return isTold && try {
        told(place.folderOrDot())
    } catch (e: Exception) {
        e.ioCause() == SystemCause.NotFound && !e.meansReplaced()
    }
}
