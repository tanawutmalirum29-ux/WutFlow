import json,subprocess,unittest
from pathlib import Path
from unittest.mock import patch
import review_clip as r

class ReviewTests(unittest.TestCase):
    def test_proxy_headers_and_secret_not_in_arguments(self):
        token='x'*64
        def run(args,**kw):
            self.assertNotIn(token,' '.join(args))
            self.assertIn(token,kw['input'])
            self.assertIn('--no-location',args)
            Path(args[args.index('-D')+1]).write_text('HTTP/1.1 200 Connection established\n\nHTTP/2 200\nX-Trace-SHA256: valid\n\n')
            Path(args[args.index('-o')+1]).write_bytes(b'{}')
            return subprocess.CompletedProcess(args,0,'200','')
        with patch.object(r.subprocess,'run',side_effect=run):
            payload,h=r.get('pool','list',token,32)
            self.assertEqual(payload,b'{}');self.assertEqual(h['X-Trace-SHA256'],'valid')
    def test_list_follows_cursor_and_rejects_other_game(self):
        def page(ident,game='pool',cursor=None):
            return json.dumps({'items':[{'id':ident,'game_id':game,'state':'queued'}],'next_cursor':cursor}).encode(),{}
        with patch.object(r,'get',side_effect=[page('a'*32,cursor='12:'+'a'*32),page('b'*32)]):
            self.assertEqual([x['id'] for x in r.items('pool','unused')],['a'*32,'b'*32])
        with patch.object(r,'get',return_value=page('a'*32,game='hayday')):
            with self.assertRaises(ValueError):list(r.items('pool','unused'))
if __name__=='__main__':unittest.main()
