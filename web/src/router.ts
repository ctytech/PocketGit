import { createRouter, createWebHistory } from 'vue-router'
import HomeView from './views/HomeView.vue'
import LoginView from './views/LoginView.vue'
import RegisterView from './views/RegisterView.vue'
import RepoView from './views/RepoView.vue'
import CreateRepoView from './views/CreateRepoView.vue'
import SearchView from './views/SearchView.vue'
import AdminView from './views/AdminView.vue'
import AccountView from './views/AccountView.vue'
import IssueDetailView from './views/IssueDetailView.vue'
import PullDetailView from './views/PullDetailView.vue'
import OrgsView from './views/OrgsView.vue'
import OrgView from './views/OrgView.vue'
import ActivityView from './views/ActivityView.vue'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'home', component: HomeView },
    { path: '/login', name: 'login', component: LoginView },
    { path: '/register', name: 'register', component: RegisterView },
    { path: '/new', name: 'create-repo', component: CreateRepoView },
    { path: '/search', name: 'search', component: SearchView },
    { path: '/admin', name: 'admin', component: AdminView },
    { path: '/account', name: 'account', component: AccountView },
    { path: '/orgs', name: 'orgs', component: OrgsView },
    { path: '/orgs/:name', name: 'org', component: OrgView, props: true },
    { path: '/activity', name: 'activity', component: ActivityView },
    { path: '/:owner/:repo', name: 'repo', component: RepoView, props: true },
    { path: '/:owner/:repo/issues/:number', name: 'issue', component: IssueDetailView, props: true },
    { path: '/:owner/:repo/pulls/:number', name: 'pull', component: PullDetailView, props: true },
  ],
})
