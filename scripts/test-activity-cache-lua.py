"""Exercise actual cache Lua scripts against an owned, disposable Redis process."""
import importlib.util,json,subprocess,time,unittest,uuid
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('core_redis_harness',ROOT/'scripts/test-core-lua.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
cmd=h.cmd
scripts={n:(ROOT/f'xyqg-core-service/src/main/resources/lua/activity/{n}.lua').read_text(encoding='utf8') for n in ['put','invalidate','negative']}
class ActivityLuaTest(unittest.TestCase):
 def setUp(self):
  prefix=f'test-activity:{{{uuid.uuid4()}}}:'
  self.keys=[prefix+x for x in ['detail','version','null']]
 def tearDown(self):cmd('DEL',*self.keys)
 def run_script(self,name,*args):return cmd('EVAL',scripts[name],3,*self.keys,*args)
 def test_old_loader_cannot_refill_after_invalidation(self):
  self.assertEqual(1,self.run_script('put',1,'v1',60));self.run_script('invalidate',2)
  self.assertEqual(0,self.run_script('put',1,'late-v1',60));self.assertIsNone(cmd('GET',self.keys[0]))
 def test_out_of_order_or_duplicate_invalidation_keeps_fresh_data(self):
  self.run_script('put',3,'v3',60)
  self.assertEqual(0,self.run_script('invalidate',2));self.assertEqual(1,self.run_script('invalidate',3))
  self.assertEqual('v3',cmd('GET',self.keys[0]))
 def test_publication_clears_negative_and_rejects_late_negative(self):
  self.assertEqual(1,self.run_script('negative',0,30));self.run_script('invalidate',1)
  self.assertIsNone(cmd('GET',self.keys[2]));self.assertEqual(0,self.run_script('negative',0,30))
 def test_concurrent_old_fills_never_survive_the_version_fence(self):
  with ThreadPoolExecutor(max_workers=16) as pool:
   actions=[lambda:self.run_script('put',1,'old',60) for _ in range(64)]
   actions.insert(16,lambda:self.run_script('invalidate',2))
   list(pool.map(lambda f:f(),actions))
  self.assertEqual('2',cmd('GET',self.keys[1]));self.assertIsNone(cmd('GET',self.keys[0]))
 def test_negative_never_overwrites_an_existing_detail(self):
  self.run_script('put',1,'detail',60);self.assertEqual(0,self.run_script('negative',1,30))
  self.assertEqual('detail',cmd('GET',self.keys[0]));self.assertIsNone(cmd('GET',self.keys[2]))
 def test_metadata_ids_are_opaque_json_strings(self):
  payload=json.dumps({'id':'9007199254740993','version':1})
  self.run_script('put',1,payload,60)
  self.assertEqual('9007199254740993',json.loads(cmd('GET',self.keys[0]))['id'])
if __name__=='__main__':
 work=ROOT/'.work/redis/test-activity-run';work.mkdir(parents=True,exist_ok=True)
 with (work/'redis.log').open('wb') as output:
  process=subprocess.Popen([str(Path(h.args.redis_server).resolve()),'--bind','127.0.0.1','--port',str(h.PORT),'--save','','--appendonly','no'],cwd=work,stdout=output,stderr=subprocess.STDOUT,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
  try:
   for _ in range(100):
    try:
     if cmd('PING')=='PONG':break
    except OSError:time.sleep(.05)
   else:raise RuntimeError('Disposable Redis did not start')
   result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(ActivityLuaTest))
   raise SystemExit(0 if result.wasSuccessful() else 1)
  finally:process.terminate();process.wait(timeout=10)
