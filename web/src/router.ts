import { createRouter, createWebHashHistory } from 'vue-router'
import HomeView from './views/HomeView.vue'
import SearchView from './views/SearchView.vue'
import DetailView from './views/DetailView.vue'
import ShelfView from './views/ShelfView.vue'
import SourcesView from './views/SourcesView.vue'
import SettingsView from './views/SettingsView.vue'

export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/', name: 'home', component: HomeView },
    { path: '/search', name: 'search', component: SearchView },
    { path: '/detail', name: 'detail', component: DetailView },
    { path: '/shelf', name: 'shelf', component: ShelfView },
    { path: '/sources', name: 'sources', component: SourcesView },
    { path: '/settings', name: 'settings', component: SettingsView }
  ]
})
