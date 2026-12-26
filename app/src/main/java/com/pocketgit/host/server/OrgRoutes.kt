package com.pocketgit.host.server

import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitException
import androidx.room.withTransaction
import com.pocketgit.host.git.GitService
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Route.orgRoutes(s: ServerServices) {
    suspend fun ApplicationCall.orgOr404(name: String): OrgEntity =
        s.db.orgs().byName(name) ?: throw ApiException(HttpStatusCode.NotFound, "Organization not found")

    suspend fun ApplicationCall.requireOrgOwner(user: UserEntity, org: OrgEntity) {
        if (user.role == UserRole.ADMIN) return
        if (s.auth.orgRole(org.id, user.id) != OrgRole.OWNER) {
            throw ApiException(HttpStatusCode.Forbidden, "Organization owner required")
        }
    }

    suspend fun ApplicationCall.requireOrgMember(user: UserEntity, org: OrgEntity) {
        if (user.role == UserRole.ADMIN) return
        if (s.auth.orgRole(org.id, user.id) == null) {
            throw ApiException(HttpStatusCode.Forbidden, "Organization membership required")
        }
    }

    route("/api/v1/orgs") {
        get {
            val user = call.requireUser(s)
            val memberships = s.db.orgMembers().byUser(user.id)
            call.respond(
                memberships.mapNotNull { m ->
                    s.db.orgs().byId(m.orgId)?.let { org ->
                        OrgDto(id = org.id, name = org.name, description = org.description, createdAt = org.createdAt, role = m.role.name)
                    }
                },
            )
        }
        post {
            val user = call.requireUser(s)
            call.requirePrimary(s)
            val body = call.receive<CreateOrgRequest>()
            if (!GitService.isValidName(body.name)) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid organization name"))
            }
            if (s.db.orgs().byName(body.name) != null || s.db.users().byUsername(body.name) != null) {
                return@post call.respond(HttpStatusCode.Conflict, ErrorDto("Name '${body.name}' is already taken"))
            }
            // The organization and its first owner in one step: an org without an owner could never be managed.
            val id = s.db.withTransaction {
                val newId = s.db.orgs().insert(OrgEntity(name = body.name, description = body.description))
                s.db.orgMembers().upsert(OrgMemberEntity(orgId = newId, userId = user.id, role = OrgRole.OWNER))
                newId
            }
            call.respond(HttpStatusCode.Created, OrgDto(id, body.name, body.description, System.currentTimeMillis(), role = OrgRole.OWNER.name))
        }

        route("/{name}") {
            get {
                val user = call.requireUser(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.respond(
                    OrgDto(org.id, org.name, org.description, org.createdAt,
                        role = s.auth.orgRole(org.id, user.id)?.name),
                )
            }

            post("/repos") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.requireOrgOwner(user, org)
                val body = call.receive<CreateRepoRequest>()
                if (!GitService.isValidName(body.name)) {
                    return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid repository name"))
                }
                if (s.db.repos().byOwnerOrgAndName(org.id, body.name) != null) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto("Repository ${body.name} already exists"))
                }
                // An unknown value used to fall back to public.
                val visibility = parseVisibility(body.visibility)
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Visibility must be public or private"))
                try {
                    s.git.createBare(org.name, body.name, body.initializeReadme, user.username, "${user.username}@pocketgit.local")
                } catch (e: GitException) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto(e.message ?: "Could not create repository"))
                }
                val repo = RepoEntity(
                    ownerId = 0, ownerOrgId = org.id, name = body.name, description = body.description, visibility = visibility,
                )
                val id = try {
                    s.db.repos().insert(repo)
                } catch (e: Exception) {
                    runCatching { s.git.delete(org.name, body.name) }
                    throw e
                }
                call.respond(HttpStatusCode.Created, s.repoDtos(listOf(repo.copy(id = id)), user).single())
            }

            get("/members") {
                val user = call.requireUser(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.requireOrgMember(user, org)
                val users = s.db.users().all().associateBy { it.id }
                call.respond(
                    s.db.orgMembers().byOrg(org.id).mapNotNull { m ->
                        users[m.userId]?.let { OrgMemberDto(it.id, it.username, m.role.name) }
                    },
                )
            }
            post("/members/{username}") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.requireOrgOwner(user, org)
                val target = s.db.users().byUsername(call.parameters["username"]!!)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("User not found"))
                val body = call.receive<UpsertOrgMemberRequest>()
                val role = runCatching { OrgRole.valueOf(body.role.uppercase()) }.getOrNull()
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid role"))
                val existing = s.db.orgMembers().find(org.id, target.id)
                if (existing?.role == OrgRole.OWNER && role == OrgRole.MEMBER && s.db.orgMembers().ownerCount(org.id) <= 1) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto("An organization must keep at least one owner"))
                }
                s.db.orgMembers().upsert(OrgMemberEntity(org.id, target.id, role))
                call.respond(OrgMemberDto(target.id, target.username, role.name))
            }
            delete("/members/{username}") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.requireOrgOwner(user, org)
                val target = s.db.users().byUsername(call.parameters["username"]!!)
                    ?: return@delete call.respond(HttpStatusCode.NotFound, ErrorDto("User not found"))
                val existing = s.db.orgMembers().find(org.id, target.id)
                    ?: return@delete call.respond(HttpStatusCode.NotFound, ErrorDto("Not a member"))
                if (existing.role == OrgRole.OWNER && s.db.orgMembers().ownerCount(org.id) <= 1) {
                    return@delete call.respond(HttpStatusCode.Conflict, ErrorDto("An organization must keep at least one owner"))
                }
                s.db.orgMembers().delete(org.id, target.id)
                call.respond(HttpStatusCode.NoContent)
            }

            get("/teams") {
                val user = call.requireUser(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.requireOrgMember(user, org)
                call.respond(s.db.teams().byOrg(org.id).map { TeamDto(it.id, it.orgId, it.name, it.description, it.createdAt) })
            }
            post("/teams") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val org = call.orgOr404(call.parameters["name"]!!)
                call.requireOrgOwner(user, org)
                val body = call.receive<CreateTeamRequest>()
                if (!GitService.isValidName(body.name)) {
                    return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid team name"))
                }
                if (s.db.teams().byOrg(org.id).any { it.name.equals(body.name, ignoreCase = true) }) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto("Team '${body.name}' already exists"))
                }
                val id = s.db.teams().insert(TeamEntity(orgId = org.id, name = body.name, description = body.description))
                call.respond(HttpStatusCode.Created, TeamDto(id, org.id, body.name, body.description, System.currentTimeMillis()))
            }

            route("/teams/{teamId}") {
                suspend fun ApplicationCall.teamOr404(org: OrgEntity): TeamEntity {
                    val team = s.db.teams().byId(parameters["teamId"]?.toLongOrNull() ?: -1)
                        ?: throw ApiException(HttpStatusCode.NotFound, "Team not found")
                    if (team.orgId != org.id) throw ApiException(HttpStatusCode.NotFound, "Team not found")
                    return team
                }
                get {
                    val user = call.requireUser(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgMember(user, org)
                    val team = call.teamOr404(org)
                    call.respond(TeamDto(team.id, team.orgId, team.name, team.description, team.createdAt))
                }
                patch {
                    val user = call.requireUser(s)
                    call.requirePrimary(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgOwner(user, org)
                    val team = call.teamOr404(org)
                    val body = call.receive<CreateTeamRequest>()
                    val name = body.name.trim().ifBlank { team.name }
                    if (!GitService.isValidName(name)) {
                        return@patch call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid team name"))
                    }
                    if (name != team.name && s.db.teams().byOrg(org.id).any { it.name.equals(name, ignoreCase = true) }) {
                        return@patch call.respond(HttpStatusCode.Conflict, ErrorDto("Team '$name' already exists"))
                    }
                    val updated = team.copy(name = name, description = body.description)
                    s.db.teams().update(updated)
                    call.respond(TeamDto(updated.id, updated.orgId, updated.name, updated.description, updated.createdAt))
                }
                delete {
                    val user = call.requireUser(s)
                    call.requirePrimary(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgOwner(user, org)
                    val team = call.teamOr404(org)
                    s.db.withTransaction {
                        s.db.teamMembers().deleteAll(team.id)
                        s.db.teamRepos().deleteAll(team.id)
                        s.db.teams().delete(team.id)
                    }
                    call.respond(HttpStatusCode.NoContent)
                }
                get("/members") {
                    val user = call.requireUser(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgMember(user, org)
                    val team = call.teamOr404(org)
                    val users = s.db.users().all().associateBy { it.id }
                    call.respond(
                        s.db.teamMembers().byTeam(team.id).mapNotNull { m ->
                            users[m.userId]?.let { TeamMemberDto(it.id, it.username) }
                        },
                    )
                }
                post("/members/{username}") {
                    val user = call.requireUser(s)
                    call.requirePrimary(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgOwner(user, org)
                    val team = call.teamOr404(org)
                    val target = s.db.users().byUsername(call.parameters["username"]!!)
                        ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("User not found"))
                    if (s.auth.orgRole(org.id, target.id) == null) {
                        return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("User is not a member of this organization"))
                    }
                    s.db.teamMembers().insert(TeamMemberEntity(team.id, target.id))
                    call.respond(TeamMemberDto(target.id, target.username))
                }
                delete("/members/{username}") {
                    val user = call.requireUser(s)
                    call.requirePrimary(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgOwner(user, org)
                    val team = call.teamOr404(org)
                    val target = s.db.users().byUsername(call.parameters["username"]!!)
                        ?: return@delete call.respond(HttpStatusCode.NotFound, ErrorDto("User not found"))
                    s.db.teamMembers().delete(team.id, target.id)
                    call.respond(HttpStatusCode.NoContent)
                }
                get("/repos") {
                    val user = call.requireUser(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgMember(user, org)
                    val team = call.teamOr404(org)
                    // One read for the repositories and their owners, not two per link.
                    val lookups = s.repoLookups(null)
                    call.respond(
                        s.db.teamRepos().byTeam(team.id).mapNotNull { link ->
                            val repo = lookups.reposById[link.repoId] ?: return@mapNotNull null
                            val ownerName = s.ownerNameFor(repo, lookups.users, lookups.orgs) ?: return@mapNotNull null
                            TeamRepoDto(repo.id, ownerName, repo.name, link.access.name)
                        },
                    )
                }
                put("/repos/{owner}/{repo}") {
                    val user = call.requireUser(s)
                    call.requirePrimary(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgOwner(user, org)
                    val team = call.teamOr404(org)
                    val (repo, ownerName) = s.requireRepo(call.parameters["owner"]!!, call.parameters["repo"]!!)
                    if (repo.ownerOrgId != org.id) {
                        return@put call.respond(HttpStatusCode.BadRequest, ErrorDto("Repository is not owned by this organization"))
                    }
                    val body = call.receive<UpsertTeamRepoRequest>()
                    val access = runCatching { CollaboratorRole.valueOf(body.access.uppercase()) }.getOrNull()
                        ?: return@put call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid access"))
                    s.db.teamRepos().upsert(TeamRepoEntity(team.id, repo.id, access))
                    call.respond(TeamRepoDto(repo.id, ownerName, repo.name, access.name))
                }
                delete("/repos/{owner}/{repo}") {
                    val user = call.requireUser(s)
                    call.requirePrimary(s)
                    val org = call.orgOr404(call.parameters["name"]!!)
                    call.requireOrgOwner(user, org)
                    val team = call.teamOr404(org)
                    val (repo, _) = s.requireRepo(call.parameters["owner"]!!, call.parameters["repo"]!!)
                    if (repo.ownerOrgId != org.id) {
                        return@delete call.respond(HttpStatusCode.BadRequest, ErrorDto("Repository is not owned by this organization"))
                    }
                    s.db.teamRepos().delete(team.id, repo.id)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}
