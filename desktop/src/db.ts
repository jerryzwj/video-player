import { DatabaseSync } from 'node:sqlite'
import { DB_PATH } from './config.js'

export const db = new DatabaseSync(DB_PATH)

db.exec('PRAGMA foreign_keys = ON')
db.exec('PRAGMA journal_mode = WAL')

db.exec(`
CREATE TABLE IF NOT EXISTS sources (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL,
  url TEXT NOT NULL UNIQUE,
  enabled INTEGER NOT NULL DEFAULT 1,
  last_sync_at INTEGER,
  status TEXT,
  message TEXT
);

CREATE TABLE IF NOT EXISTS categories (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  source_id INTEGER NOT NULL,
  type_id TEXT NOT NULL,
  name TEXT NOT NULL,
  pid TEXT NOT NULL DEFAULT '',
  UNIQUE(source_id, type_id),
  FOREIGN KEY(source_id) REFERENCES sources(id) ON DELETE CASCADE
);

-- 分类归并映射：上游 type_id → 本地归并分类名；target 为空表示该上游分类不入库
CREATE TABLE IF NOT EXISTS category_mappings (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  source_id INTEGER NOT NULL,
  type_id TEXT NOT NULL,
  target TEXT NOT NULL DEFAULT '',
  UNIQUE(source_id, type_id),
  FOREIGN KEY(source_id) REFERENCES sources(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS settings (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS videos (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  source_id INTEGER NOT NULL,
  vod_id TEXT NOT NULL,
  type_id TEXT NOT NULL DEFAULT '',
  name TEXT NOT NULL,
  norm_name TEXT NOT NULL,
  pic TEXT NOT NULL DEFAULT '',
  remarks TEXT NOT NULL DEFAULT '',
  year TEXT NOT NULL DEFAULT '',
  area TEXT NOT NULL DEFAULT '',
  lang TEXT NOT NULL DEFAULT '',
  score TEXT NOT NULL DEFAULT '',
  actors TEXT NOT NULL DEFAULT '',
  intro TEXT NOT NULL DEFAULT '',
  meta TEXT NOT NULL DEFAULT '',
  vod_time TEXT NOT NULL DEFAULT '',
  vod_time_add INTEGER NOT NULL DEFAULT 0,
  last_seen_at INTEGER NOT NULL DEFAULT 0,
  first_seen_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  UNIQUE(source_id, vod_id),
  FOREIGN KEY(source_id) REFERENCES sources(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS lines (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  video_id INTEGER NOT NULL,
  name TEXT NOT NULL,
  sort INTEGER NOT NULL,
  FOREIGN KEY(video_id) REFERENCES videos(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS episodes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  line_id INTEGER NOT NULL,
  name TEXT NOT NULL,
  url TEXT NOT NULL,
  sort INTEGER NOT NULL,
  FOREIGN KEY(line_id) REFERENCES lines(id) ON DELETE CASCADE
);

DROP TABLE IF EXISTS videos_fts;
CREATE VIRTUAL TABLE videos_fts USING fts5(
  video_id UNINDEXED,
  name,
  actors,
  intro,
  tokenize = 'trigram'
);
INSERT INTO videos_fts (video_id, name, actors, intro) SELECT id, name, actors, intro FROM videos;
`)

/** 旧库补列：缺列则 ALTER，不重建、不丢数据 */
function ensureColumn(table: string, col: string, ddl: string): void {
  const cols = db.prepare(`PRAGMA table_info(${table})`).all() as unknown as { name: string }[]
  if (!cols.some((c) => c.name === col)) {
    db.exec(`ALTER TABLE ${table} ADD COLUMN ${ddl}`)
  }
}

ensureColumn('videos', 'vod_time', "vod_time TEXT NOT NULL DEFAULT ''")
ensureColumn('videos', 'vod_time_add', 'vod_time_add INTEGER NOT NULL DEFAULT 0')
ensureColumn('videos', 'last_seen_at', 'last_seen_at INTEGER NOT NULL DEFAULT 0')

/** 业务查询索引：老库启动时幂等补齐，覆盖列表筛选/排序、详情页线路与选集检索 */
db.exec(`
  CREATE INDEX IF NOT EXISTS idx_videos_source_type ON videos(source_id, type_id);
  CREATE INDEX IF NOT EXISTS idx_videos_norm ON videos(norm_name);
  CREATE INDEX IF NOT EXISTS idx_videos_updated ON videos(updated_at DESC);
  CREATE INDEX IF NOT EXISTS idx_videos_year ON videos(year DESC);
  CREATE INDEX IF NOT EXISTS idx_videos_area ON videos(area);
  CREATE INDEX IF NOT EXISTS idx_lines_video ON lines(video_id);
  CREATE INDEX IF NOT EXISTS idx_episodes_line ON episodes(line_id);
`)

export interface SourceRow {
  id: number
  name: string
  url: string
  enabled: number
  last_sync_at: number | null
  status: string | null
  message: string | null
}

export interface CategoryRow {
  id: number
  source_id: number
  type_id: string
  name: string
  pid: string
  count: number
}

export interface VideoRow {
  id: number
  source_id: number
  vod_id: string
  type_id: string
  name: string
  norm_name: string
  pic: string
  remarks: string
  year: string
  area: string
  lang: string
  score: string
  actors: string
  intro: string
  meta: string
  vod_time: string
  vod_time_add: number
  last_seen_at: number
  first_seen_at: number
  updated_at: number
}

export interface LineRow {
  id: number
  video_id: number
  name: string
  sort: number
}

export interface EpisodeRow {
  id: number
  line_id: number
  name: string
  url: string
  sort: number
}
