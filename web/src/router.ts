import { createRouter, createWebHistory } from 'vue-router'

const HomeView = () => import('./views/HomeView.vue')
const LoginView = () => import('./views/LoginView.vue')
const RegisterView = () => import('./views/RegisterView.vue')
const RepoView = () => import('./views/RepoView.vue')
const RepositoriesView = () => import('./views/RepositoriesView.vue')
const CreateRepoView = () => import('./views/CreateRepoView.vue')
const SearchView = () => import('./views/SearchView.vue')
const AdminView = () => import('./views/AdminView.vue')
const AccountView = () => import('./views/AccountView.vue')
const IssueDetailView = () => import('./views/IssueDetailView.vue')
const PullDetailView = () => import('./views/PullDetailView.vue')
const OrgsView = () => import('./views/OrgsView.vue')
const OrgView = () => import('./views/OrgView.vue')
const ActivityView = () => import('./views/ActivityView.vue')
const LicensesView = () => import('./views/LicensesView.vue')
const NotFoundView = () => import('./views/NotFoundView.vue')

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'home', component: HomeView },
    { path: '/repos', name: 'repositories', component: RepositoriesView },
    { path: '/login', name: 'login', component: LoginView, meta: { bare: true } },
    { path: '/register', name: 'register', component: RegisterView, meta: { bare: true } },
    { path: '/new', name: 'create-repo', component: CreateRepoView },
    { path: '/search', name: 'search', component: SearchView },
    { path: '/admin', name: 'admin', component: AdminView },
    { path: '/account', name: 'account', component: AccountView },
    { path: '/orgs', name: 'orgs', component: OrgsView },
    { path: '/orgs/:name', name: 'org', component: OrgView, props: true },
    { path: '/activity', name: 'activity', component: ActivityView },
    { path: '/licenses', name: 'licenses', component: LicensesView },
    { path: '/:owner/:repo', name: 'repo', component: RepoView, props: true },
    { path: '/:owner/:repo/issues/:number', name: 'issue', component: IssueDetailView, props: true },
    { path: '/:owner/:repo/pulls/:number', name: 'pull', component: PullDetailView, props: true },
    // Deeper unknown paths get the not-found page instead of a blank one.
    { path: '/:pathMatch(.*)*', name: 'not-found', component: NotFoundView },
  ],
  scrollBehavior(to, from, savedPosition) {
    return savedPosition || { top: 0 }
  },
})

router.afterEach((to) => {
  const leaf = typeof to.name === 'string' ? to.name.replace(/-/g, ' ') : 'PocketGit'
  document.title = leaf === 'home' ? 'PocketGit' : leaf.charAt(0).toUpperCase() + leaf.slice(1) + ' · PocketGit'
})
