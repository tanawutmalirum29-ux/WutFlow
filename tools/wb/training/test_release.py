"""Release gate negative tests and temporary-key crypto fixture. Never production."""
import copy
import unittest
import sqlite3
import tempfile
from pathlib import Path
from types import SimpleNamespace
from hashlib import sha256

from tools.wb.training.corpus import canonical
from tools.wb.training.release import (check_corpus_ready,check_holdout,approval_check,
        validate_model_schema,verify_sig,openssl,pointer_sql,insertion_sql,PIN_SHA256,MODEL_KEYS)
from tools.wb.training.simulator import DEFAULT_WEIGHTS,FEATURES

# Deliberately artificial values used only to test rejection paths/schema
# and local SQLite syntax. No test constructs reviewed production evidence
# or releases a model under the trusted WutFlow key.
FIXTURE=SimpleNamespace(fixture=True,ready=True,heldout=(),profile="test.fixture.only")


class ReleaseCoreTests(unittest.TestCase):
    def test_fixture_and_unready_corpus_blocked(self):
        with self.assertRaisesRegex(ValueError,"synthetic"):
            check_corpus_ready(FIXTURE)
        with self.assertRaisesRegex(ValueError,"unready"):
            check_corpus_ready(SimpleNamespace(fixture=False,ready=False,heldout=(),profile="test.fixture.only"))
        with self.assertRaisesRegex(ValueError,"independent"):
            check_corpus_ready(SimpleNamespace(fixture=False,ready=True,heldout=[("s",0,())],profile="test.fixture.only"))

    def test_synthetic_benchmark_rejected(self):
        artificial=SimpleNamespace(dataset_sha256="a"*64,registry_sha256="b"*64,rule_sha256="c"*64,heldout=())
        bad={"schema":1,"source":"synthetic_test","mode":"replay","dataset_sha256":"a"*64,
             "registry_sha256":"b"*64,"rule_sha256":"c"*64}
        with self.assertRaisesRegex(ValueError,"actual-corpus"):
            check_holdout(bad,artificial,DEFAULT_WEIGHTS,DEFAULT_WEIGHTS)

    def test_unmatched_and_insufficient_holdout_rejected(self):
        # Mock report structure for gate errors, not an actual benchmark.
        artificial=SimpleNamespace(dataset_sha256="a"*64,registry_sha256="b"*64,rule_sha256="c"*64,heldout=())
        bad={"schema":1,"source":"simulation_heldout","mode":"replay","dataset_sha256":"a"*64,
             "registry_sha256":"b"*64,"rule_sha256":"c"*64,"candidate_weights":list(DEFAULT_WEIGHTS),
             "champion_weights":list(DEFAULT_WEIGHTS),"pairs":99}
        with self.assertRaisesRegex(ValueError,"holdout pairs"):
            check_holdout(bad,artificial,DEFAULT_WEIGHTS,DEFAULT_WEIGHTS)
        bad["pairs"]=100;bad["simulated_episodes"]=100
        with self.assertRaisesRegex(ValueError,"simulated episode count"):
            check_holdout(bad,artificial,DEFAULT_WEIGHTS,DEFAULT_WEIGHTS)
        bad["candidate_weights"][0]+=1
        with self.assertRaisesRegex(ValueError,"candidate"):
            check_holdout(bad,artificial,DEFAULT_WEIGHTS,DEFAULT_WEIGHTS)

    def test_holdout_regression_rejected_before_approval(self):
        artificial=SimpleNamespace(dataset_sha256="a"*64,registry_sha256="b"*64,rule_sha256="c"*64,
                                   heldout=[("x",0,()),("y",0,()),("z",0,())])
        stat={"episodes":100,"mean_placements":5,"median_placements":5,"p10_placements":3,
              "completed_batch_rate":.4,"mean_rows_cleared":1,"mean_columns_cleared":1}
        bad={"schema":1,"source":"simulation_heldout","mode":"replay","dataset_sha256":"a"*64,
             "registry_sha256":"b"*64,"rule_sha256":"c"*64,"candidate_weights":list(DEFAULT_WEIGHTS),
             "champion_weights":list(DEFAULT_WEIGHTS),"pairs":100,"simulated_episodes":200,
             "wins":0,"losses":100,"ties":0,"source_session_pairs":{"x":34,"y":33,"z":33},
             "source_session_count":3,"champion":stat,"candidate":{**stat,"p10_placements":2}}
        with self.assertRaisesRegex(ValueError,"p10_placements"):
            check_holdout(bad,artificial,DEFAULT_WEIGHTS,DEFAULT_WEIGHTS)

    def test_missing_approval_and_wrong_digest(self):
        with self.assertRaisesRegex(ValueError,"approval"):
            approval_check({},{"dataset_sha256":"a"*64})
        synthetic={"schema":1,"kind":"wb_model_release_approval","decision":"approve_immutable",
                   "review_attestation":"actual_device_evidence_reviewed_and_candidate_benchmarked",
                   "reviewer":"synthetic negative test", "dataset_sha256":"b"*64}
        with self.assertRaisesRegex(ValueError,"dataset"):
            approval_check(synthetic,{"dataset_sha256":"a"*64})

    def test_pointer_requires_separate_approval(self):
        plan={"owner":"fixture-owner","profile_id":"fixture.invalid","model_version":"2","dataset_version":"d"*64,
              "model_manifest_sha256":"a"*64,"dataset_manifest_sha256":"b"*64}
        with self.assertRaisesRegex(ValueError,"separate"):
            pointer_sql(plan,{"decision":"approve_immutable"})
        ptr={**plan,"schema":1,"kind":"wb_latest_pointer_approval","decision":"approve_latest","reviewer":"fixture only",
             "previous_model_version":"3","previous_dataset_version":None}
        with self.assertRaisesRegex(ValueError,"rollback"):
            pointer_sql(plan,ptr)

    def test_manifest_candidate_rejected(self):
        payload=canonical({"schema":1,"model_type":"linear_board_features_v1","weights":dict(zip(FEATURES,DEFAULT_WEIGHTS))})
        bad={k:"fixture" for k in MODEL_KEYS}
        bad["status"]="candidate"
        with self.assertRaisesRegex(ValueError,"manifest schema"):
            validate_model_schema(bad,payload)


class ReleaseFilesystemTests(unittest.TestCase):
    def test_crypto_temporary_fixture_key_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            d=Path(tmp);key=d/"NON_PRODUCTION_TEST.pem";public=d/"public.der";sig=d/"signature.der"
            manifest=d/"TEST_MANIFEST.json"
            manifest.write_bytes(canonical({"schema":1,"source":"synthetic_test","status":"test_only"}))
            openssl("genpkey","-algorithm","EC","-pkeyopt","ec_paramgen_curve:P-256","-out",key)
            openssl("pkey","-in",key,"-pubout","-outform","DER","-out",public)
            openssl("dgst","-sha256","-sign",key,"-out",sig,manifest)
            self.assertTrue(verify_sig(manifest,sig,public))
            with self.assertRaisesRegex(ValueError,"pinned"):
                verify_sig(manifest,sig,public,PIN_SHA256)
            manifest.write_bytes(manifest.read_bytes()+b" ")
            with self.assertRaisesRegex(ValueError,"OpenSSL"):
                verify_sig(manifest,sig,public)

    def test_sql_immutable_and_pointer_cas_fixture(self):
        # Isolated in-memory SQLite fixture, not D1 or live operation.
        ddl="""CREATE TABLE wb_artifacts(owner TEXT,kind TEXT,profile TEXT,version TEXT,manifest_b64 TEXT,
        manifest_sha256 TEXT,signature_b64 TEXT,weights_b64 TEXT,weights_sha256 TEXT,status TEXT,validated_ms INTEGER,
        PRIMARY KEY(owner,kind,profile,version)); CREATE TABLE wb_artifact_pointers(owner TEXT,kind TEXT,profile TEXT,
        version TEXT,PRIMARY KEY(owner,kind,profile));"""
        with tempfile.TemporaryDirectory() as t:
            root=Path(t)
            for name in ("models","datasets"):
                d=root/name;d.mkdir();(d/"manifest.json").write_bytes(canonical({"source":"synthetic_test","kind":name}))
                (d/"manifest.sig").write_bytes(b"NOT_A_REAL_SIGNATURE_TEST_ONLY")
            (root/"models/weights.json").write_bytes(b"TEST_ONLY")
            plan={"owner":"fixture-owner","profile_id":"fixture.invalid","model_version":"2","dataset_version":"d"*64,
                  "model_manifest_sha256":sha256((root/"models/manifest.json").read_bytes()).hexdigest(),
                  "dataset_manifest_sha256":sha256((root/"datasets/manifest.json").read_bytes()).hexdigest()}
            db=sqlite3.connect(":memory:");db.executescript(ddl)
            sql=insertion_sql(root,plan)
            self.assertNotIn("wb_artifact_pointers",sql)
            db.executescript(sql);db.executescript(sql)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM wb_artifacts").fetchone()[0],2)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM wb_artifact_pointers").fetchone()[0],0)
            approved={**plan,"schema":1,"kind":"wb_latest_pointer_approval","decision":"approve_latest",
                       "reviewer":"fixture SQL test","previous_model_version":None,"previous_dataset_version":None}
            db.executescript(pointer_sql(plan,approved))
            self.assertEqual(db.execute("SELECT COUNT(*) FROM wb_artifact_pointers").fetchone()[0],2)
            # A stale expected pointer cannot overwrite existing rows.
            db.execute("UPDATE wb_artifact_pointers SET version='9' WHERE kind='models'")
            db.executescript(pointer_sql(plan,approved))
            self.assertEqual(db.execute("SELECT version FROM wb_artifact_pointers WHERE kind='models'").fetchone()[0],"9")
            (root/"models/manifest.json").write_bytes(b"different immutable version")
            with self.assertRaises(sqlite3.IntegrityError):
                db.executescript(insertion_sql(root,plan))


if __name__=="__main__":unittest.main()
