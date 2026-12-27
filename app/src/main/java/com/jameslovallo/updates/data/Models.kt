package com.jameslovallo.updates.data

enum class UpdateStage {
    CHECKING,
    DOWNLOADING,
    INSTALLING,
    AWAITING_CONFIRMATION,
}

/** Transient work state for one tracked repo. A null [stage] with a non-null [error] means the last try failed. */
data class UpdateProgress(
    val stage: UpdateStage?,
    val error: String? = null,
)

/**
 * A GitHub Actions workflow run. With [failed] false it is running now, with [failed] true the latest finished
 * run failed. [previousDurationMillis] is the duration of the previous finished run.
 */
data class ActiveBuild(
    val startedAtMillis: Long? = null,
    val previousDurationMillis: Long? = null,
    val runUrl: String? = null,
    val failed: Boolean = false,
)

/**
 * One app that the user tracks. [repo] is the GitHub "owner/name" and is the stable identity.
 * The pending* fields remember a system-confirmed install until its result arrives.
 */
data class TrackedApp(
    val repo: String,
    val name: String,
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val iconFile: String? = null,
    val installedKey: String? = null,
    val latestKey: String? = null,
    val latestTag: String? = null,
    val updateAvailable: Boolean = false,
    val pendingKey: String? = null,
    val pendingVersionCode: Long? = null,
    val pendingVersionName: String? = null,
    val pendingPackageName: String? = null,
    val pendingIconFile: String? = null,
    val pendingName: String? = null,
)

data class ReleaseAsset(
    val id: Long,
    val name: String,
    val size: Long,
    val downloadUrl: String,
    val updatedAt: String = "",
)

data class ReleaseInfo(
    val id: Long,
    val tagName: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<ReleaseAsset> = emptyList(),
)

data class RepoInfo(
    val fullName: String,
    val name: String,
    val description: String? = null,
)

data class RepoSearchResult(
    val fullName: String,
    val description: String? = null,
    val stars: Int = 0,
)
