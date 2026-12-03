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

CREATE VIRTUAL TABLE IF NOT EXISTS videos_fts USING fts5(
  video_id UNINDEXED,
  name,
  actors,
  intro
);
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
