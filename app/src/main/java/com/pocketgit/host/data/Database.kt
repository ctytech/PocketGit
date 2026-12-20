package com.pocketgit.host.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter fun fromUserRole(value: UserRole): String = value.name
    @TypeConverter fun toUserRole(value: String): UserRole = UserRole.valueOf(value)
    @TypeConverter fun fromVisibility(value: Visibility): String = value.name
    @TypeConverter fun toVisibility(value: String): Visibility = Visibility.valueOf(value)
    @TypeConverter fun fromServerRole(value: ServerRole): String = value.name
    @TypeConverter fun toServerRole(value: String): ServerRole = ServerRole.valueOf(value)
    @TypeConverter fun fromIssueState(value: IssueState): String = value.name
    @TypeConverter fun toIssueState(value: String): IssueState = IssueState.valueOf(value)
    @TypeConverter fun fromPrState(value: PullRequestState): String = value.name
    @TypeConverter fun toPrState(value: String): PullRequestState = PullRequestState.valueOf(value)
    @TypeConverter fun fromCollabRole(value: CollaboratorRole): String = value.name
    @TypeConverter fun toCollabRole(value: String): CollaboratorRole = CollaboratorRole.valueOf(value)
}

@Database(
    entities = [
        UserEntity::class, InviteEntity::class, SessionEntity::class,
        PersonalAccessTokenEntity::class, SshKeyEntity::class, RepoEntity::class,
        CollaboratorEntity::class, IssueEntity::class, IssueCommentEntity::class,
        LabelEntity::class, IssueLabelEntity::class, PullRequestEntity::class,
        PrCommentEntity::class, ReleaseEntity::class, ReleaseAssetEntity::class,
        WebhookEntity::class, WebhookDeliveryEntity::class, BackupPeerEntity::class,
        SettingEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class PocketGitDatabase : RoomDatabase() {
    abstract fun users(): UserDao
    abstract fun invites(): InviteDao
    abstract fun sessions(): SessionDao
    abstract fun tokens(): TokenDao
    abstract fun sshKeys(): SshKeyDao
    abstract fun repos(): RepoDao
    abstract fun collaborators(): CollaboratorDao
    abstract fun issues(): IssueDao
    abstract fun labels(): LabelDao
    abstract fun pullRequests(): PullRequestDao
    abstract fun releases(): ReleaseDao
    abstract fun webhooks(): WebhookDao
    abstract fun backupPeers(): BackupPeerDao
    abstract fun settings(): SettingsDao
    abstract fun snapshot(): SnapshotDao

    companion object {
        @Volatile private var instance: PocketGitDatabase? = null
        fun get(context: Context): PocketGitDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext, PocketGitDatabase::class.java, "pocketgit.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}

@Dao
interface UserDao {
    @androidx.room.Query("SELECT * FROM users WHERE id = :id") suspend fun byId(id: Long): UserEntity?
    @androidx.room.Query("SELECT * FROM users WHERE username COLLATE NOCASE = :username") suspend fun byUsername(username: String): UserEntity?
    @androidx.room.Query("SELECT * FROM users ORDER BY username") suspend fun all(): List<UserEntity>
    @androidx.room.Query("SELECT COUNT(*) FROM users") suspend fun count(): Int
    @androidx.room.Insert suspend fun insert(user: UserEntity): Long
    @androidx.room.Update suspend fun update(user: UserEntity)
}

@Dao
interface InviteDao {
    @androidx.room.Insert suspend fun insert(invite: InviteEntity): Long
    @androidx.room.Query("SELECT * FROM invites WHERE codeHash = :hash") suspend fun byHash(hash: String): InviteEntity?
    @androidx.room.Query("SELECT * FROM invites ORDER BY createdAt DESC") suspend fun all(): List<InviteEntity>
    @androidx.room.Query("DELETE FROM invites WHERE id = :id") suspend fun delete(id: Long)
    @androidx.room.Update suspend fun update(invite: InviteEntity)
}

@Dao
interface SessionDao {
    @androidx.room.Insert suspend fun insert(session: SessionEntity)
    @androidx.room.Query("SELECT * FROM sessions WHERE tokenHash = :hash") suspend fun byHash(hash: String): SessionEntity?
    @androidx.room.Query("DELETE FROM sessions WHERE tokenHash = :hash") suspend fun delete(hash: String)
    @androidx.room.Query("DELETE FROM sessions WHERE expiresAt < :now") suspend fun prune(now: Long)
}

@Dao
interface TokenDao {
    @androidx.room.Insert suspend fun insert(token: PersonalAccessTokenEntity): Long
    @androidx.room.Query("SELECT * FROM personal_access_tokens WHERE tokenHash = :hash") suspend fun byHash(hash: String): PersonalAccessTokenEntity?
    @androidx.room.Query("SELECT * FROM personal_access_tokens WHERE userId = :userId ORDER BY createdAt DESC") suspend fun byUser(userId: Long): List<PersonalAccessTokenEntity>
    @androidx.room.Query("DELETE FROM personal_access_tokens WHERE id = :id AND userId = :userId") suspend fun delete(id: Long, userId: Long)
    @androidx.room.Update suspend fun update(token: PersonalAccessTokenEntity)
}

@Dao
interface SshKeyDao {
    @androidx.room.Insert suspend fun insert(key: SshKeyEntity): Long
    @androidx.room.Query("SELECT * FROM ssh_keys WHERE userId = :userId ORDER BY createdAt DESC") suspend fun byUser(userId: Long): List<SshKeyEntity>
    @androidx.room.Query("DELETE FROM ssh_keys WHERE id = :id AND userId = :userId") suspend fun delete(id: Long, userId: Long)
}

@Dao
interface RepoDao {
    @androidx.room.Insert suspend fun insert(repo: RepoEntity): Long
    @androidx.room.Update suspend fun update(repo: RepoEntity)
    @androidx.room.Query("SELECT * FROM repos WHERE id = :id") suspend fun byId(id: Long): RepoEntity?
    @androidx.room.Query("SELECT * FROM repos WHERE ownerId = :ownerId AND name COLLATE NOCASE = :name") suspend fun byOwnerAndName(ownerId: Long, name: String): RepoEntity?
    @androidx.room.Query("SELECT * FROM repos ORDER BY updatedAt DESC") suspend fun all(): List<RepoEntity>
    @androidx.room.Query("SELECT * FROM repos WHERE visibility = 'PUBLIC' ORDER BY updatedAt DESC") suspend fun publicRepos(): List<RepoEntity>
    @androidx.room.Query("DELETE FROM repos WHERE id = :id") suspend fun delete(id: Long)
    @androidx.room.Query("SELECT COUNT(*) FROM issues WHERE repoId = :repoId") suspend fun nextIssueNumber(repoId: Long): Int
    @androidx.room.Query("SELECT COUNT(*) FROM pull_requests WHERE repoId = :repoId") suspend fun nextPrNumber(repoId: Long): Int
}

@Dao
interface CollaboratorDao {
    @androidx.room.Query("SELECT * FROM collaborators WHERE repoId = :repoId") suspend fun byRepo(repoId: Long): List<CollaboratorEntity>
    @androidx.room.Query("SELECT * FROM collaborators WHERE repoId = :repoId AND userId = :userId") suspend fun find(repoId: Long, userId: Long): CollaboratorEntity?
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun upsert(c: CollaboratorEntity)
    @androidx.room.Query("DELETE FROM collaborators WHERE repoId = :repoId AND userId = :userId") suspend fun delete(repoId: Long, userId: Long)
    @androidx.room.Query("DELETE FROM collaborators WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
    @androidx.room.Query("SELECT * FROM collaborators ORDER BY repoId, userId") suspend fun byRepoAll(): List<CollaboratorEntity>
    @androidx.room.Query("DELETE FROM collaborators") suspend fun deleteAllRepos()
}

@Dao
interface IssueDao {
    @androidx.room.Insert suspend fun insert(issue: IssueEntity): Long
    @androidx.room.Update suspend fun update(issue: IssueEntity)
    @androidx.room.Query("SELECT * FROM issues WHERE repoId = :repoId ORDER BY number DESC") suspend fun byRepo(repoId: Long): List<IssueEntity>
    @androidx.room.Query("SELECT * FROM issues WHERE id = :id") suspend fun byId(id: Long): IssueEntity?
    @androidx.room.Query("SELECT * FROM issue_comments WHERE issueId = :issueId ORDER BY createdAt ASC") suspend fun comments(issueId: Long): List<IssueCommentEntity>
    @androidx.room.Insert suspend fun insertComment(comment: IssueCommentEntity): Long
    @androidx.room.Query("DELETE FROM issues WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
    @androidx.room.Query("DELETE FROM issue_comments WHERE issueId IN (SELECT id FROM issues WHERE repoId = :repoId)") suspend fun deleteAllComments(repoId: Long)
    @androidx.room.Query("DELETE FROM issue_labels WHERE issueId IN (SELECT id FROM issues WHERE repoId = :repoId)") suspend fun deleteAllLabels(repoId: Long)
}

@Dao
interface LabelDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun upsert(label: LabelEntity)
    @androidx.room.Query("SELECT * FROM labels WHERE repoId = :repoId ORDER BY name") suspend fun byRepo(repoId: Long): List<LabelEntity>
    @androidx.room.Query("SELECT labelName FROM issue_labels WHERE issueId = :issueId ORDER BY labelName") suspend fun forIssue(issueId: Long): List<String>
    @androidx.room.Query("DELETE FROM issue_labels WHERE issueId = :issueId") suspend fun clearForIssue(issueId: Long)
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun addToIssue(link: IssueLabelEntity)
    @androidx.room.Query("DELETE FROM labels WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
}

@Dao
interface PullRequestDao {
    @androidx.room.Insert suspend fun insert(pr: PullRequestEntity): Long
    @androidx.room.Update suspend fun update(pr: PullRequestEntity)
    @androidx.room.Query("SELECT * FROM pull_requests WHERE repoId = :repoId ORDER BY number DESC") suspend fun byRepo(repoId: Long): List<PullRequestEntity>
    @androidx.room.Query("SELECT * FROM pull_requests WHERE id = :id") suspend fun byId(id: Long): PullRequestEntity?
    @androidx.room.Query("SELECT * FROM pr_comments WHERE pullRequestId = :prId ORDER BY createdAt ASC") suspend fun comments(prId: Long): List<PrCommentEntity>
    @androidx.room.Insert suspend fun insertComment(comment: PrCommentEntity): Long
    @androidx.room.Query("DELETE FROM pull_requests WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
    @androidx.room.Query("DELETE FROM pr_comments WHERE pullRequestId IN (SELECT id FROM pull_requests WHERE repoId = :repoId)") suspend fun deleteAllComments(repoId: Long)
}

@Dao
interface ReleaseDao {
    @androidx.room.Insert suspend fun insert(release: ReleaseEntity): Long
    @androidx.room.Query("SELECT * FROM releases WHERE repoId = :repoId ORDER BY createdAt DESC") suspend fun byRepo(repoId: Long): List<ReleaseEntity>
    @androidx.room.Query("SELECT * FROM releases WHERE id = :id") suspend fun byId(id: Long): ReleaseEntity?
    @androidx.room.Query("SELECT * FROM releases WHERE repoId = :repoId AND tag = :tag") suspend fun byTag(repoId: Long, tag: String): ReleaseEntity?
    @androidx.room.Insert suspend fun insertAsset(asset: ReleaseAssetEntity): Long
    @androidx.room.Query("SELECT * FROM release_assets WHERE releaseId = :releaseId ORDER BY createdAt ASC") suspend fun assets(releaseId: Long): List<ReleaseAssetEntity>
    @androidx.room.Query("SELECT * FROM release_assets WHERE id = :id") suspend fun assetById(id: Long): ReleaseAssetEntity?
    @androidx.room.Query("DELETE FROM releases WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
    @androidx.room.Query("DELETE FROM release_assets WHERE releaseId IN (SELECT id FROM releases WHERE repoId = :repoId)") suspend fun deleteAllAssets(repoId: Long)
}

@Dao
interface WebhookDao {
    @androidx.room.Insert suspend fun insert(webhook: WebhookEntity): Long
    @androidx.room.Update suspend fun update(webhook: WebhookEntity)
    @androidx.room.Query("SELECT * FROM webhooks WHERE repoId = :repoId ORDER BY createdAt DESC") suspend fun byRepo(repoId: Long): List<WebhookEntity>
    @androidx.room.Query("SELECT * FROM webhooks WHERE id = :id") suspend fun byId(id: Long): WebhookEntity?
    @androidx.room.Query("SELECT * FROM webhooks WHERE repoId = :repoId AND enabled = 1") suspend fun enabledForRepo(repoId: Long): List<WebhookEntity>
    @androidx.room.Query("DELETE FROM webhooks WHERE id = :id") suspend fun delete(id: Long)
    @androidx.room.Query("DELETE FROM webhooks WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
    @androidx.room.Insert suspend fun insertDelivery(delivery: WebhookDeliveryEntity)
}

@Dao
interface BackupPeerDao {
    @androidx.room.Insert suspend fun insert(peer: BackupPeerEntity): Long
    @androidx.room.Update suspend fun update(peer: BackupPeerEntity)
    @androidx.room.Query("SELECT * FROM backup_peers ORDER BY pairedAt DESC") suspend fun all(): List<BackupPeerEntity>
    @androidx.room.Query("DELETE FROM backup_peers WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface SettingsDao {
    @androidx.room.Query("SELECT value FROM settings WHERE key = :key") suspend fun get(key: String): String?
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun put(setting: SettingEntity)
    @androidx.room.Query("SELECT * FROM settings") suspend fun all(): List<SettingEntity>
}

/** Read-all / delete-all accessors used only by backup snapshot export/import. */
@Dao
interface SnapshotDao {
    @androidx.room.Query("SELECT * FROM users ORDER BY id") suspend fun usersAll(): List<UserEntity>
    @androidx.room.Query("DELETE FROM users") suspend fun usersDeleteAll()
    @androidx.room.Query("SELECT * FROM invites ORDER BY id") suspend fun invitesAll(): List<InviteEntity>
    @androidx.room.Query("DELETE FROM invites") suspend fun invitesDeleteAll()
    @androidx.room.Query("SELECT * FROM personal_access_tokens ORDER BY id") suspend fun tokensAll(): List<PersonalAccessTokenEntity>
    @androidx.room.Query("DELETE FROM personal_access_tokens") suspend fun tokensDeleteAll()
    @androidx.room.Query("SELECT * FROM ssh_keys ORDER BY id") suspend fun sshKeysAll(): List<SshKeyEntity>
    @androidx.room.Query("DELETE FROM ssh_keys") suspend fun sshKeysDeleteAll()
    @androidx.room.Query("DELETE FROM repos") suspend fun reposDeleteAll()
    @androidx.room.Query("SELECT * FROM collaborators ORDER BY repoId, userId") suspend fun collaboratorsAll(): List<CollaboratorEntity>
    @androidx.room.Query("SELECT * FROM issues ORDER BY id") suspend fun issuesAll(): List<IssueEntity>
    @androidx.room.Query("SELECT * FROM issue_comments ORDER BY id") suspend fun issueCommentsAll(): List<IssueCommentEntity>
    @androidx.room.Query("SELECT * FROM labels ORDER BY repoId, name") suspend fun labelsAll(): List<LabelEntity>
    @androidx.room.Query("SELECT * FROM issue_labels ORDER BY issueId, labelName") suspend fun issueLabelsAll(): List<IssueLabelEntity>
    @androidx.room.Query("SELECT * FROM pull_requests ORDER BY id") suspend fun pullRequestsAll(): List<PullRequestEntity>
    @androidx.room.Query("SELECT * FROM pr_comments ORDER BY id") suspend fun prCommentsAll(): List<PrCommentEntity>
    @androidx.room.Query("SELECT * FROM releases ORDER BY id") suspend fun releasesAll(): List<ReleaseEntity>
    @androidx.room.Query("SELECT * FROM release_assets ORDER BY id") suspend fun releaseAssetsAll(): List<ReleaseAssetEntity>
    @androidx.room.Query("SELECT * FROM webhooks ORDER BY id") suspend fun webhooksAll(): List<WebhookEntity>
    @androidx.room.Query("DELETE FROM webhooks") suspend fun webhooksDeleteAll()
    @androidx.room.Query("DELETE FROM collaborators") suspend fun collaboratorsDeleteAll()
    @androidx.room.Query("DELETE FROM issues") suspend fun issuesDeleteAll()
    @androidx.room.Query("DELETE FROM issue_comments") suspend fun issueCommentsDeleteAll()
    @androidx.room.Query("DELETE FROM issue_labels") suspend fun issueLabelsDeleteAll()
    @androidx.room.Query("DELETE FROM labels") suspend fun labelsDeleteAll()
    @androidx.room.Query("DELETE FROM pull_requests") suspend fun pullRequestsDeleteAll()
    @androidx.room.Query("DELETE FROM pr_comments") suspend fun prCommentsDeleteAll()
    @androidx.room.Query("DELETE FROM releases") suspend fun releasesDeleteAll()
    @androidx.room.Query("DELETE FROM release_assets") suspend fun releaseAssetsDeleteAll()
}
