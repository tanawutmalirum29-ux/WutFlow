"""Private replay + separately marked generated fixtures; no images in source control."""
from pathlib import Path
import tempfile, unittest, os, json
from PIL import Image, ImageDraw
import numpy as np
from wb_geometry import *
LABELS=json.loads(Path(__file__).with_name("evidence_labels.json").read_text())
FIXTURES={f["id"]:(f["manual_board_mask"],f["manual_tray_masks_left_to_right"]) for f in LABELS["fixtures"]}
PRIVATE=Path(os.getenv("WB_PRIVATE_FIXTURES", str(Path(__file__).resolve().parent.parent/'wb-private')))

class PrivateReplay(unittest.TestCase):
    @unittest.skipUnless((PRIVATE/'game-portrait.png').exists(),"private screenshots not distributed")
    def test_actual_4_screenshots(self):
        for name,(board,tray) in FIXTURES.items():
            with self.subTest(name=name):
                r=analyze(PRIVATE/f'{name}-portrait.png')
                self.assertEqual(r['decision'],'candidate_observation')
                self.assertEqual(board,r['board_mask'])
                self.assertEqual(tray,[s['mask'] for s in r['tray']])
                self.assertTrue(all(s['status']=='pending' for s in r['tray']))
                self.assertEqual(sum(sum(c=='1' for c in row) for row in board.split('/')),r['board_mask'].count('1'))
    @unittest.skipUnless((PRIVATE/'game-landscape.png').exists(),"private screenshots not distributed")
    def test_explicit_orientation_variants(self):
        for name,(board,tray) in FIXTURES.items():
            with self.subTest(name=name):
                p=analyze(PRIVATE/f'{name}-landscape.png',90)
                r=analyze(PRIVATE/f'{name}-portrait.png')
                self.assertEqual(p['board_mask'],r['board_mask'])
                self.assertEqual([s['shape_id'] for s in p['tray']],[s['shape_id'] for s in r['tray']])
    @unittest.skipUnless((PRIVATE/'game-portrait.png').exists(),"private screenshots not distributed")
    def test_derived_resolution_and_grayscale_variants(self):
        # Transformations, not additional independent game observations.
        with tempfile.TemporaryDirectory() as tmp:
            for name,(board,tray) in FIXTURES.items():
                for factor in (.72,1.22):
                    with self.subTest(name=name,factor=factor):
                        im=Image.open(PRIVATE/f'{name}-portrait.png').convert('L')
                        im=im.resize((round(im.width*factor),round(im.height*factor)),Image.Resampling.BILINEAR)
                        path=Path(tmp)/'scaled.png'; im.save(path)
                        r=analyze(path)
                        self.assertEqual(r['decision'],'candidate_observation')
                        self.assertEqual(r['board_mask'],board)
                        self.assertEqual([s['mask'] for s in r['tray']],tray)
    @unittest.skipUnless((PRIVATE/'game-landscape.png').exists(),"private screenshots not distributed")
    def test_wrong_orientation_abstains(self):
        self.assertEqual(analyze(PRIVATE/'game-landscape.png',0)['decision'],'abstain')

class SyntheticOnly(unittest.TestCase):
    def test_geometry_id_trims_only_empty_margins_preserves_orientation(self):
        a,id_a=normalized_mask_id(['0000','0110','0100','0000'])
        self.assertEqual(a,'11/10')
        self.assertEqual(id_a,normalized_mask_id(['11','10'])[1])
        self.assertNotEqual(id_a,normalized_mask_id(['01','11'])[1])
        self.assertNotEqual(id_a,normalized_mask_id(['10','11'])[1])
        for mask in ([],['0'],['1','1x'],['10','01'],['1','11']):
            with self.assertRaises(ValueError): normalized_mask_id(mask)
    def test_empty_blacked_and_random_screens_abstain(self):
        rng=np.random.default_rng(7925)
        for a in (np.zeros((900,500),dtype='uint8'),np.full((900,500),70,dtype='uint8'),rng.integers(0,256,size=(900,500),dtype='uint8')):
            r,reason=detect_board(a.astype(float));self.assertIsNone(r,reason)
    def test_solid_square_is_not_grid(self):
        a=np.full((1000,600),90.);a[200:700,50:550]=40
        r,reason=detect_board(a);self.assertIsNone(r,reason)
    def test_grid_without_tray_does_not_authorize_observation(self):
        a=np.full((1100,660),100,dtype=np.uint8)
        x,y,s=58,190,64
        a[y:y+8*s,x:x+8*s]=60
        for j in range(1,8):
            a[y+j*s-2:y+j*s+2,x:x+8*s]=40
            a[y:y+8*s,x+j*s-2:x+j*s+2]=40
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/'no-tray.png';Image.fromarray(a).save(p)
            self.assertEqual(analyze(p)['decision'],'abstain')
    def test_ambiguous_board_cells(self):
        a=np.full((320,320),60.)
        a[0:40,0:40]=68 # lowcontrast flat cell, cannot infer ordinary occupancy
        state,stats=board_occupancy(a,Rect(0,0,320,320))
        self.assertIn('?',state)
        self.assertEqual(stats['unknown_cells'],1)

    def test_synthetic_palette_change_and_multicolor_same_geometry_ids(self):
        # Synthetic only: generated geometry exists solely to test the detector.
        # No generated shape enters the observed shape registry.
        def draw_fixture(path,colors):
            im=Image.new("RGB",(640,1120),(50,80,130));d=ImageDraw.Draw(im)
            x,y,p=60,180,65
            d.rectangle((x,y,x+8*p-1,y+8*p-1),fill=(25,42,70))
            for i in range(1,8):
                d.line((x,y+i*p,x+8*p-1,y+i*p),fill=(12,23,46),width=3)
                d.line((x+i*p,y,x+i*p,y+8*p-1),fill=(12,23,46),width=3)
            def block(left,top,s,col):
                hi=tuple(min(255,int(v*.65+90)) for v in col);lo=tuple(int(v*.35) for v in col)
                d.rectangle((left,top,left+s-1,top+s-1),fill=lo)
                z=max(3,round(s*.16))
                d.polygon([(left,top),(left+s-1,top),(left+s-z-1,top+z),(left+z,top+z),(left+z,top+s-z-1),(left,top+s-1)],fill=hi)
                d.rectangle((left+z,top+z,left+s-z-1,top+s-z-1),fill=col)
            for i,(r,c) in enumerate([(0,0),(2,3),(6,7)]):block(x+c*p,y+r*p,p,colors[i%len(colors)])
            pitch=30
            for q,(mask,cx) in enumerate(zip(["1/1/1/1","111/001/001","11/10"],[120,320,520])):
                rows=mask.split('/');lx=round(cx-len(rows[0])*pitch/2);ty=round(865-len(rows)*pitch/2)
                for i,row in enumerate(rows):
                    for j,cell in enumerate(row):
                        if cell=='1':block(lx+j*pitch,ty+i*pitch,pitch,colors[(i+j+q)%len(colors)])
            im.save(path)
        ids=[]
        with tempfile.TemporaryDirectory() as tmp:
            for colors in [[(230,70,48),(45,180,50),(50,100,240)],[(180,100,40),(150,60,200),(30,170,210)]]:
                p=Path(tmp)/"synthetic.png";draw_fixture(p,colors)
                r=analyze(p)
                self.assertEqual(r['decision'],'candidate_observation')
                self.assertEqual(r['board_mask'],"10000000/00000000/00010000/00000000/00000000/00000000/00000001/00000000")
                self.assertEqual([x['mask'] for x in r['tray']],["1/1/1/1","111/001/001","11/10"])
                ids.append([x['shape_id'] for x in r['tray']])
        self.assertEqual(ids[0],ids[1])

if __name__=='__main__':unittest.main()
