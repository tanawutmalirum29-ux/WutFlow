import base64
import io
import json
import tempfile
import unittest
from pathlib import Path
import numpy as np
from PIL import Image
from knowledge import DIM, sha, fingerprint
from import_review_inbox import read_entry

class ReviewInboxTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name);self.model=fingerprint(b'model','1.0.0')
        picture=io.BytesIO();Image.new('RGB',(32,32),(30,50,80)).save(picture,format='PNG')
        png=picture.getvalue()
        self.record=dict(schema=1,confirmed=True,ai_version='1.6.2',model=self.model,
            label=dict(id='machine.bakery',name_th='เตาอบ',name_en='Bakery',category='machine',kind='BAKERY',states=[],state=''),
            quality=.9,embedding_le_f32=base64.b64encode(np.eye(1,DIM,dtype='<f4').tobytes()).decode(),
            crop_png=base64.b64encode(png).decode(),crop_sha256=sha(png))
    def write(self,record):
        content=json.dumps(record).encode();path=self.root/(sha(content)+'.json');path.write_bytes(content);return path
    def test_valid_and_reject_unsafe_fields(self):
        _,sample,vec,image=read_entry(self.write(self.record),self.model)
        self.assertEqual(sample['id'],'machine.bakery');self.assertEqual(image.size,(32,32));self.assertEqual(vec.size,DIM)
        for patch in ({'confirmed':False},{'coordinates':[1,2]},{'crop_sha256':'0'*64},{'quality':0},{'embedding_le_f32':'AA=='},{'model':{}}, {'screenshot':'secret'}):
            with self.subTest(patch=patch),self.assertRaises(ValueError):
                read_entry(self.write(self.record|patch),self.model)
