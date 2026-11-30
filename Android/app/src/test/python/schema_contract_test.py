"""Host SQLite checks of the actual packaged Schema26 migrations, not Android runtime proof."""
import json
import pathlib
import sqlite3
import unittest

ASSETS = pathlib.Path(__file__).resolve().parents[2] / "main" / "assets" / "database"

def migrate(db, start=0, through=26):
    for version in range(start + 1, through + 1):
        statements = json.loads((ASSETS / f"migration-{version:02}.json").read_text())
        for statement in statements:
            assert sqlite3.complete_statement(statement), (version, statement)
            db.execute(statement)
        db.execute(f"PRAGMA user_version={version}")

class SchemaContractTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.execute("PRAGMA foreign_keys=ON")
        migrate(self.db)
    def tearDown(self):
        self.db.close()
    def seed(self):
        self.db.execute("INSERT INTO source(id,name,root_path,created_at) VALUES(1,'Test','/test',0)")
        self.db.execute("INSERT INTO work(id,title,source_id,folder_path,folder_rel,created_at,updated_at) VALUES(1,'Original',1,'/test/work','work',0,0)")
        self.db.execute("INSERT INTO track(id,work_id,file_name,file_path,file_type,created_at) VALUES(1,1,'a.wav','/test/work/a.wav','wav',0)")
    def test_empty_install_has_no_private_or_demo_media(self):
        self.assertEqual(26, self.db.execute("PRAGMA user_version").fetchone()[0])
        for table in ["source", "work", "track", "creator", "work_attachment", "subtitle_track", "play_history", "play_statistic"]:
            self.assertEqual(0, self.db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0])
        self.assertEqual([(1, 0), (2, 1)], self.db.execute("SELECT id,is_clips FROM playlist_group ORDER BY id").fetchall())
        self.assertEqual("ok", self.db.execute("PRAGMA integrity_check").fetchone()[0])
    def test_trigger_statements_are_not_split_at_inner_semicolons(self):
        sql = json.loads((ASSETS / "migration-17.json").read_text())
        trigger = [s for s in sql if "CREATE TRIGGER preserve_listening_metadata" in s][0]
        self.assertIn("UPDATE play_statistic", trigger)
        self.assertIn("UPDATE play_history", trigger)
        self.assertTrue(trigger.strip().endswith("END;"))
    def test_default_favorite_membership_tracks_boolean(self):
        self.seed()
        self.db.execute("UPDATE work SET favorite=1 WHERE id=1")
        self.assertEqual([(1, 1)], self.db.execute("SELECT * FROM favorite_membership").fetchall())
        self.db.execute("UPDATE work SET favorite=0 WHERE id=1")
        self.assertEqual([], self.db.execute("SELECT * FROM favorite_membership").fetchall())
    def test_track_and_attachment_same_numeric_id_are_distinct(self):
        self.seed()
        self.db.execute("INSERT INTO work_attachment(id,work_id,relative_path,kind,byte_count) VALUES(1,1,'video.mp4','video',1)")
        self.db.execute("INSERT INTO playlist_entry(group_id,track_id,title,work_title,created_at) VALUES(1,1,'A','W',0)")
        self.db.execute("INSERT INTO playlist_entry(group_id,attachment_id,title,work_title,created_at) VALUES(1,1,'V','W',0)")
        self.db.execute("DELETE FROM work_attachment WHERE id=1")
        self.assertEqual([(1, None)], self.db.execute("SELECT track_id,attachment_id FROM playlist_entry").fetchall())
    def test_independent_clip_survives_original_work_and_keeps_subtitle_snapshot(self):
        self.seed()
        self.db.execute("INSERT INTO playlist_entry(id,group_id,track_id,title,work_title,start_ms,end_ms,clip_filename,created_at) VALUES(1,2,1,'Clip','W',0,1000,'clip.wav',0)")
        self.db.execute("INSERT INTO playlist_clip_subtitle VALUES(1,'{\"cues\":[]}')")
        self.db.execute("DELETE FROM work WHERE id=1")
        self.assertEqual((None, "clip.wav"), self.db.execute("SELECT track_id,clip_filename FROM playlist_entry").fetchone())
        self.assertEqual(1, self.db.execute("SELECT COUNT(*) FROM playlist_clip_subtitle").fetchone()[0])
    def test_delete_work_preserves_historical_title_and_creator(self):
        self.seed()
        self.db.execute("INSERT INTO creator(id,name,created_at,updated_at) VALUES(1,'Creator',0,0)")
        self.db.execute("UPDATE work SET title_override='Edited',library_kind='personal',creator_id=1 WHERE id=1")
        self.db.execute("INSERT INTO play_statistic(date_key,hour_slot,work_id,seconds) VALUES('2026-11-28',1,1,30)")
        self.db.execute("DELETE FROM work WHERE id=1")
        self.assertEqual(("Edited", "personal", "Creator", 30), self.db.execute("SELECT title,library_kind,creator_name,seconds FROM play_statistic").fetchone())
    def test_play_count_counts_sessions_not_checkpoints(self):
        self.seed()
        self.db.execute("INSERT INTO play_history(session_id,started_at,start_date_key,start_time_zone_id,work_id,track_id,work_title,track_title,is_saved_clip,seconds) VALUES('s',0,'2026-11-28','UTC',1,1,'W','T',0,1)")
        self.db.execute("UPDATE play_history SET seconds=seconds+3 WHERE session_id='s'")
        self.assertEqual(1, self.db.execute("SELECT play_count FROM work WHERE id=1").fetchone()[0])
    def test_playlist_append_trigger_keeps_existing_order(self):
        self.seed()
        for index in range(3):
            self.db.execute("INSERT INTO playlist_entry(group_id,title,work_title,merged_ms,clip_filename,created_at) VALUES(2,?,'W',1000,?,0)", (str(index), f"clip{index}.wav"))
        self.db.execute("UPDATE playlist_entry SET sort_order=10 WHERE id=1")
        self.db.execute("INSERT INTO playlist_entry(group_id,title,work_title,merged_ms,clip_filename,created_at) VALUES(2,'last','W',1000,'last.wav',0)")
        self.assertEqual(11, self.db.execute("SELECT sort_order FROM playlist_entry WHERE title='last'").fetchone()[0])
    def test_failed_multitable_import_rolls_back(self):
        self.seed()
        self.db.commit()
        before = self.db.execute("SELECT COUNT(*) FROM track").fetchone()[0]
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                self.db.execute("INSERT INTO track(work_id,file_name,file_path,file_type,created_at) VALUES(1,'b.wav','/test/b.wav','wav',0)")
                self.db.execute("INSERT INTO track(work_id,file_name,file_path,file_type,created_at) VALUES(1,'duplicate.wav','/test/work/a.wav','wav',0)")
        self.assertEqual(before, self.db.execute("SELECT COUNT(*) FROM track").fetchone()[0])
    def test_upgrade_from_v7_preserves_existing_playlist_ids(self):
        legacy = sqlite3.connect(":memory:")
        legacy.execute("PRAGMA foreign_keys=ON"); migrate(legacy, through=7)
        legacy.execute("INSERT INTO source(id,name,created_at) VALUES(1,'S',0)")
        legacy.execute("INSERT INTO work(id,title,source_id,folder_path,created_at,updated_at) VALUES(1,'W',1,'w',0,0)")
        legacy.execute("INSERT INTO track(id,work_id,file_name,file_path,file_type,created_at) VALUES(1,1,'a','a','wav',0)")
        legacy.execute("INSERT INTO playlist_entry(id,track_id,title,work_title,created_at) VALUES(73,1,'A','W',0)")
        migrate(legacy, start=7)
        self.assertEqual((73, 1, 1, 73), legacy.execute("SELECT id,track_id,group_id,sort_order FROM playlist_entry").fetchone())
        self.assertEqual([], legacy.execute("PRAGMA foreign_key_check").fetchall()); legacy.close()

if __name__ == "__main__":
    unittest.main(verbosity=2)
