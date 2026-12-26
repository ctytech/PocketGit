package com.pocketgit.host.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    // Each reader falls back to the safest value instead of throwing: one
    // odd row must not take every query that touches the table down with it.
    @TypeConverter fun fromUserRole(value: UserRole): String = value.name
    @TypeConverter fun toUserRole(value: String): UserRole = runCatching { UserRole.valueOf(value) }.getOrDefault(UserRole.USER)
    @TypeConverter fun fromVisibility(value: Visibility): String = value.name
    @TypeConverter fun toVisibility(value: String): Visibility = runCatching { Visibility.valueOf(value) }.getOrDefault(Visibility.PRIVATE)
    @TypeConverter fun fromServerRole(value: ServerRole): String = value.name
    @TypeConverter fun toServerRole(value: String): ServerRole = runCatching { ServerRole.valueOf(value) }.getOrDefault(ServerRole.PRIMARY)
    @TypeConverter fun fromIssueState(value: IssueState): String = value.name
    @TypeConverter fun toIssueState(value: String): IssueState = runCatching { IssueState.valueOf(value) }.getOrDefault(IssueState.OPEN)
    @TypeConverter fun fromPrState(value: PullRequestState): String = value.name
    @TypeConverter fun toPrState(value: String): PullRequestState = runCatching { PullRequestState.valueOf(value) }.getOrDefault(PullRequestState.CLOSED)
    @TypeConverter fun fromCollabRole(value: CollaboratorRole): String = value.name
    @TypeConverter fun toCollabRole(value: String): CollaboratorRole = runCatching { CollaboratorRole.valueOf(value) }.getOrDefault(CollaboratorRole.READ)
    @TypeConverter fun fromOrgRole(value: OrgRole): String = value.name
    @TypeConverter fun toOrgRole(value: String): OrgRole = runCatching { OrgRole.valueOf(value) }.getOrDefault(OrgRole.MEMBER)
}

@Database(
    entities = [
        UserEntity::class, InviteEntity::class, SessionEntity::class,
        PersonalAccessTokenEntity::class, SshKeyEntity::class, RepoEntity::class,
        CollaboratorEntity::class, IssueEntity::class, IssueCommentEntity::class,
        LabelEntity::class, IssueLabelEntity::class, PullRequestEntity::class,
        PrCommentEntity::class, ReleaseEntity::class, ReleaseAssetEntity::class,
        LfsObjectEntity::class,
        WebhookEntity::class, WebhookDeliveryEntity::class, BackupPeerEntity::class,
        OrgEntity::class, OrgMemberEntity::class, TeamEntity::class, TeamMemberEntity::class,
        TeamRepoEntity::class, StarEntity::class, WatchEntity::class, ActivityEntity::class,
        SettingEntity::class,
    ],
    version = 4,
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
    abstract fun lfsObjects(): LfsObjectDao
    abstract fun webhooks(): WebhookDao
    abstract fun backupPeers(): BackupPeerDao
    abstract fun orgs(): OrgDao
    abstract fun orgMembers(): OrgMemberDao
    abstract fun teams(): TeamDao
    abstract fun teamMembers(): TeamMemberDao
    abstract fun teamRepos(): TeamRepoDao
    abstract fun stars(): StarDao
    abstract fun watches(): WatchDao
    abstract fun activities(): ActivityDao
    abstract fun settings(): SettingsDao
    abstract fun snapshot(): SnapshotDao

    companion object {
        @Volatile private var instance: PocketGitDatabase? = null
        fun get(context: Context): PocketGitDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext, PocketGitDatabase::class.java, "pocketgit.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).fallbackToDestructiveMigration().build().also { instance = it }
            }

        /** v1 -> v2: orgs/teams, forks, stars/watches/activity. Preserves all existing rows. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE repos ADD COLUMN ownerOrgId INTEGER")
                db.execSQL("ALTER TABLE repos ADD COLUMN forkOfId INTEGER")
                db.execSQL("ALTER TABLE repos ADD COLUMN forkNetworkId INTEGER")
                db.execSQL("ALTER TABLE pull_requests ADD COLUMN headRepoId INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS `orgs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `org_members` (`orgId` INTEGER NOT NULL, `userId` INTEGER NOT NULL, `role` TEXT NOT NULL, PRIMARY KEY(`orgId`, `userId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `teams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `orgId` INTEGER NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `team_members` (`teamId` INTEGER NOT NULL, `userId` INTEGER NOT NULL, PRIMARY KEY(`teamId`, `userId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `team_repos` (`teamId` INTEGER NOT NULL, `repoId` INTEGER NOT NULL, `access` TEXT NOT NULL, PRIMARY KEY(`teamId`, `repoId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `stars` (`userId` INTEGER NOT NULL, `repoId` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `repoId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `watches` (`userId` INTEGER NOT NULL, `repoId` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `repoId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `activities` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `repoId` INTEGER NOT NULL, `actorId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `summary` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
            }
        }

        /**
         * v2 -> v3: Git LFS object metadata and revocable per-device pairing
         * tokens. Older releases kept one global token in settings; copy it
         * into each existing peer so paired phones keep working until revoked.
         */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE backup_peers ADD COLUMN token TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE backup_peers SET token = COALESCE((SELECT value FROM settings WHERE key = 'backup.pairing_token'), '') WHERE token = ''")
                db.execSQL("CREATE TABLE IF NOT EXISTS `lfs_objects` (`repoId` INTEGER NOT NULL, `oid` TEXT NOT NULL, `size` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`repoId`, `oid`))")
            }
        }

        /** v3 -> v4: why a webhook delivery failed, for the delivery history. Existing rows have none. */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE webhook_deliveries ADD COLUMN error TEXT")
            }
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
    @androidx.room.Query("SELECT * FROM repos WHERE ownerOrgId = :orgId AND name COLLATE NOCASE = :name") suspend fun byOwnerOrgAndName(orgId: Long, name: String): RepoEntity?
    @androidx.room.Query("SELECT * FROM repos WHERE forkNetworkId = :networkId ORDER BY createdAt") suspend fun byForkNetwork(networkId: Long): List<RepoEntity>
    @androidx.room.Query("SELECT * FROM repos WHERE forkOfId = :parentId ORDER BY createdAt") suspend fun forksOf(parentId: Long): List<RepoEntity>
    @androidx.room.Query("SELECT * FROM repos ORDER BY updatedAt DESC") suspend fun all(): List<RepoEntity>
    @androidx.room.Query("SELECT * FROM repos WHERE visibility = 'PUBLIC' ORDER BY updatedAt DESC") suspend fun publicRepos(): List<RepoEntity>
    @androidx.room.Query("DELETE FROM repos WHERE id = :id") suspend fun delete(id: Long)
    // MAX, not COUNT: a number must never be reused, whatever happens to the rows.
    @androidx.room.Query("SELECT COALESCE(MAX(number), 0) + 1 FROM issues WHERE repoId = :repoId") suspend fun nextIssueNumber(repoId: Long): Int
    @androidx.room.Query("SELECT COALESCE(MAX(number), 0) + 1 FROM pull_requests WHERE repoId = :repoId") suspend fun nextPrNumber(repoId: Long): Int
}

@Dao
interface CollaboratorDao {
    @androidx.room.Query("SELECT * FROM collaborators WHERE repoId = :repoId") suspend fun byRepo(repoId: Long): List<CollaboratorEntity>
    @androidx.room.Query("SELECT * FROM collaborators WHERE repoId = :repoId AND userId = :userId") suspend fun find(repoId: Long, userId: Long): CollaboratorEntity?
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun upsert(c: CollaboratorEntity)
    @androidx.room.Query("DELETE FROM collaborators WHERE repoId = :repoId AND userId = :userId") suspend fun delete(repoId: Long, userId: Long)
    @androidx.room.Query("DELETE FROM collaborators WHERE repoId = :repoId") suspend fun deleteAll(repoId: Long)
    @androidx.room.Query("SELECT * FROM collaborators ORDER BY repoId, userId") suspend fun byRepoAll(): List<CollaboratorEntity>
    @androidx.room.Query("SELECT * FROM collaborators WHERE userId = :userId") suspend fun byUser(userId: Long): List<CollaboratorEntity>
    @androidx.room.Query("DELETE FROM collaborators") suspend fun deleteAllRepos()
}

@Dao
interface IssueDao {
    @androidx.room.Insert suspend fun insert(issue: IssueEntity): Long
    @androidx.room.Update suspend fun update(issue: IssueEntity)
    @androidx.room.Query("SELECT * FROM issues WHERE repoId = :repoId ORDER BY number DESC") suspend fun byRepo(repoId: Long): List<IssueEntity>
    @androidx.room.Query("SELECT * FROM issues WHERE id = :id") suspend fun byId(id: Long): IssueEntity?
    @androidx.room.Query("SELECT * FROM issues WHERE repoId = :repoId AND number = :number") suspend fun byNumber(repoId: Long, number: Int): IssueEntity?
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
    @androidx.room.Query("SELECT * FROM pull_requests WHERE repoId = :repoId AND number = :number") suspend fun byNumber(repoId: Long, number: Int): PullRequestEntity?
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
interface LfsObjectDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insert(obj: LfsObjectEntity)
    @androidx.room.Query("SELECT * FROM lfs_objects WHERE repoId = :repoId AND oid = :oid") suspend fun find(repoId: Long, oid: String): LfsObjectEntity?
    @androidx.room.Query("SELECT * FROM lfs_objects WHERE repoId = :repoId ORDER BY createdAt DESC") suspend fun byRepo(repoId: Long): List<LfsObjectEntity>
    @androidx.room.Query("SELECT * FROM lfs_objects ORDER BY repoId, createdAt") suspend fun all(): List<LfsObjectEntity>
    @androidx.room.Query("DELETE FROM lfs_objects WHERE repoId = :repoId") suspend fun deleteForRepo(repoId: Long)
    @androidx.room.Query("DELETE FROM lfs_objects") suspend fun deleteAll()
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
    /** The newest [limit] delivery attempts of one hook, newest first. */
    @androidx.room.Query("SELECT * FROM webhook_deliveries WHERE webhookId = :webhookId ORDER BY id DESC LIMIT :limit")
    suspend fun deliveriesFor(webhookId: Long, limit: Int): List<WebhookDeliveryEntity>
    @androidx.room.Query("DELETE FROM webhook_deliveries WHERE webhookId = :webhookId") suspend fun deleteDeliveries(webhookId: Long)
    @androidx.room.Query("DELETE FROM webhook_deliveries WHERE webhookId IN (SELECT id FROM webhooks WHERE repoId = :repoId)") suspend fun deleteDeliveriesForRepo(repoId: Long)
    /** Keeps only the newest [keep] deliveries of one hook; the history is a diagnostics aid, not an audit log. */
    @androidx.room.Query("DELETE FROM webhook_deliveries WHERE webhookId = :webhookId AND id NOT IN (SELECT id FROM webhook_deliveries WHERE webhookId = :webhookId ORDER BY id DESC LIMIT :keep)")
    suspend fun pruneDeliveries(webhookId: Long, keep: Int)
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

@Dao
interface OrgDao {
    @androidx.room.Insert suspend fun insert(org: OrgEntity): Long
    @androidx.room.Update suspend fun update(org: OrgEntity)
    @androidx.room.Query("SELECT * FROM orgs WHERE id = :id") suspend fun byId(id: Long): OrgEntity?
    @androidx.room.Query("SELECT * FROM orgs WHERE name COLLATE NOCASE = :name") suspend fun byName(name: String): OrgEntity?
    @androidx.room.Query("SELECT * FROM orgs ORDER BY name") suspend fun all(): List<OrgEntity>
    @androidx.room.Query("DELETE FROM orgs WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface OrgMemberDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun upsert(m: OrgMemberEntity)
    @androidx.room.Query("SELECT * FROM org_members WHERE orgId = :orgId ORDER BY userId") suspend fun byOrg(orgId: Long): List<OrgMemberEntity>
    @androidx.room.Query("SELECT * FROM org_members WHERE orgId = :orgId AND userId = :userId") suspend fun find(orgId: Long, userId: Long): OrgMemberEntity?
    @androidx.room.Query("DELETE FROM org_members WHERE userId = :userId") suspend fun deleteAllForUser(userId: Long)
    @androidx.room.Query("SELECT * FROM org_members WHERE userId = :userId ORDER BY orgId") suspend fun byUser(userId: Long): List<OrgMemberEntity>
    @androidx.room.Query("DELETE FROM org_members WHERE orgId = :orgId AND userId = :userId") suspend fun delete(orgId: Long, userId: Long)
    @androidx.room.Query("DELETE FROM org_members WHERE orgId = :orgId") suspend fun deleteAll(orgId: Long)
    @androidx.room.Query("SELECT COUNT(*) FROM org_members WHERE orgId = :orgId AND role = 'OWNER'") suspend fun ownerCount(orgId: Long): Int
}

@Dao
interface TeamDao {
    @androidx.room.Insert suspend fun insert(team: TeamEntity): Long
    @androidx.room.Update suspend fun update(team: TeamEntity)
    @androidx.room.Query("SELECT * FROM teams WHERE id = :id") suspend fun byId(id: Long): TeamEntity?
    @androidx.room.Query("SELECT * FROM teams WHERE orgId = :orgId ORDER BY name") suspend fun byOrg(orgId: Long): List<TeamEntity>
    @androidx.room.Query("DELETE FROM teams WHERE id = :id") suspend fun delete(id: Long)
    @androidx.room.Query("DELETE FROM teams WHERE orgId = :orgId") suspend fun deleteAll(orgId: Long)
}

@Dao
interface TeamMemberDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insert(m: TeamMemberEntity)
    @androidx.room.Query("SELECT * FROM team_members WHERE teamId = :teamId ORDER BY userId") suspend fun byTeam(teamId: Long): List<TeamMemberEntity>
    @androidx.room.Query("SELECT * FROM team_members WHERE userId = :userId") suspend fun byUser(userId: Long): List<TeamMemberEntity>
    @androidx.room.Query("DELETE FROM team_members WHERE teamId = :teamId AND userId = :userId") suspend fun delete(teamId: Long, userId: Long)
    @androidx.room.Query("DELETE FROM team_members WHERE teamId = :teamId") suspend fun deleteAll(teamId: Long)
}

@Dao
interface TeamRepoDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun upsert(link: TeamRepoEntity)
    @androidx.room.Query("SELECT * FROM team_repos WHERE teamId = :teamId ORDER BY repoId") suspend fun byTeam(teamId: Long): List<TeamRepoEntity>
    @androidx.room.Query("SELECT * FROM team_repos WHERE repoId = :repoId") suspend fun byRepo(repoId: Long): List<TeamRepoEntity>
    @androidx.room.Query("DELETE FROM team_repos WHERE teamId = :teamId AND repoId = :repoId") suspend fun delete(teamId: Long, repoId: Long)
    @androidx.room.Query("DELETE FROM team_repos WHERE teamId = :teamId") suspend fun deleteAll(teamId: Long)
    @androidx.room.Query("DELETE FROM team_repos WHERE repoId = :repoId") suspend fun deleteAllForRepo(repoId: Long)
}

/** Row of a GROUP BY count. */
data class RepoCount(val repoId: Long, val count: Int)

@Dao
interface StarDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insert(star: StarEntity)
    @androidx.room.Query("SELECT COUNT(*) FROM stars WHERE repoId = :repoId") suspend fun countForRepo(repoId: Long): Int
    @androidx.room.Query("SELECT EXISTS(SELECT 1 FROM stars WHERE userId = :userId AND repoId = :repoId)") suspend fun isStarred(userId: Long, repoId: Long): Boolean
    /** Star counts for every repository at once, for lists. */
    @androidx.room.Query("SELECT repoId, COUNT(*) AS count FROM stars GROUP BY repoId") suspend fun countsByRepo(): List<RepoCount>
    @androidx.room.Query("SELECT * FROM stars WHERE userId = :userId ORDER BY createdAt DESC") suspend fun byUser(userId: Long): List<StarEntity>
    @androidx.room.Query("DELETE FROM stars WHERE userId = :userId AND repoId = :repoId") suspend fun delete(userId: Long, repoId: Long)
    @androidx.room.Query("DELETE FROM stars WHERE repoId = :repoId") suspend fun deleteAllForRepo(repoId: Long)
}

@Dao
interface WatchDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insert(watch: WatchEntity)
    @androidx.room.Query("SELECT EXISTS(SELECT 1 FROM watches WHERE userId = :userId AND repoId = :repoId)") suspend fun isWatching(userId: Long, repoId: Long): Boolean
    @androidx.room.Query("SELECT * FROM watches WHERE userId = :userId ORDER BY createdAt DESC") suspend fun byUser(userId: Long): List<WatchEntity>
    @androidx.room.Query("DELETE FROM watches WHERE userId = :userId AND repoId = :repoId") suspend fun delete(userId: Long, repoId: Long)
    @androidx.room.Query("DELETE FROM watches WHERE repoId = :repoId") suspend fun deleteAllForRepo(repoId: Long)
}

@Dao
interface ActivityDao {
    @androidx.room.Insert suspend fun insert(a: ActivityEntity)
    @androidx.room.Query("SELECT * FROM activities ORDER BY createdAt DESC, id DESC LIMIT :limit") suspend fun recent(limit: Int): List<ActivityEntity>
    @androidx.room.Query("SELECT * FROM activities WHERE repoId IN (:repoIds) ORDER BY createdAt DESC, id DESC LIMIT :limit") suspend fun forRepos(repoIds: List<Long>, limit: Int): List<ActivityEntity>
    @androidx.room.Query("DELETE FROM activities WHERE repoId = :repoId") suspend fun deleteAllForRepo(repoId: Long)
}

/** Read-all / delete-all accessors used only by backup snapshot export/import. */
@Dao
interface SnapshotDao {
    @androidx.room.Query("DELETE FROM sessions") suspend fun sessionsDeleteAll()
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
    @androidx.room.Query("SELECT * FROM lfs_objects ORDER BY repoId, createdAt") suspend fun lfsObjectsAll(): List<LfsObjectEntity>
    @androidx.room.Query("DELETE FROM lfs_objects") suspend fun lfsObjectsDeleteAll()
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
    @androidx.room.Query("SELECT * FROM orgs ORDER BY id") suspend fun orgsAll(): List<OrgEntity>
    @androidx.room.Query("DELETE FROM orgs") suspend fun orgsDeleteAll()
    @androidx.room.Query("SELECT * FROM org_members ORDER BY orgId, userId") suspend fun orgMembersAll(): List<OrgMemberEntity>
    @androidx.room.Query("DELETE FROM org_members") suspend fun orgMembersDeleteAll()
    @androidx.room.Query("SELECT * FROM teams ORDER BY id") suspend fun teamsAll(): List<TeamEntity>
    @androidx.room.Query("DELETE FROM teams") suspend fun teamsDeleteAll()
    @androidx.room.Query("SELECT * FROM team_members ORDER BY teamId, userId") suspend fun teamMembersAll(): List<TeamMemberEntity>
    @androidx.room.Query("DELETE FROM team_members") suspend fun teamMembersDeleteAll()
    @androidx.room.Query("SELECT * FROM team_repos ORDER BY teamId, repoId") suspend fun teamReposAll(): List<TeamRepoEntity>
    @androidx.room.Query("DELETE FROM team_repos") suspend fun teamReposDeleteAll()
    @androidx.room.Query("SELECT * FROM stars ORDER BY userId, repoId") suspend fun starsAll(): List<StarEntity>
    @androidx.room.Query("DELETE FROM stars") suspend fun starsDeleteAll()
    @androidx.room.Query("SELECT * FROM watches ORDER BY userId, repoId") suspend fun watchesAll(): List<WatchEntity>
    @androidx.room.Query("DELETE FROM watches") suspend fun watchesDeleteAll()
    @androidx.room.Query("SELECT * FROM activities ORDER BY id") suspend fun activitiesAll(): List<ActivityEntity>
    @androidx.room.Query("DELETE FROM activities") suspend fun activitiesDeleteAll()
}
