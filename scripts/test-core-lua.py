"""Run stock/rate/token scripts against a disposable real Redis (no third-party Python packages).
Usage: python scripts/test-core-lua.py --redis-server /path/to/redis-server[.exe]
The helper owns its Redis process, uses a random port and deletes only its temporary keys.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import socket
import subprocess
import time
import unittest
import uuid

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("--redis-server", required=True)
parser.add_argument("--project-root")
parser.add_argument("--state-file")
parser.add_argument("--work-dir")
args, remaining = parser.parse_known_args()
if args.project_root: ROOT = Path(args.project_root).resolve()
with socket.socket() as probe:
    probe.bind(("127.0.0.1", 0))
    PORT = probe.getsockname()[1]

def cmd(*parts):
    encoded = [str(p).encode("utf-8") for p in parts]
    wire = b"*" + str(len(encoded)).encode() + b"\r\n"
    for p in encoded:
        wire += b"$" + str(len(p)).encode() + b"\r\n" + p + b"\r\n"
    with socket.create_connection(("127.0.0.1", PORT), timeout=5) as sock:
        sock.sendall(wire)
        f = sock.makefile("rb")
        def read():
            kind = f.read(1)
            line = f.readline().rstrip(b"\r\n")
            if kind == b"-": raise RuntimeError(line.decode())
            if kind == b":": return int(line)
            if kind == b"+": return line.decode()
            if kind == b"$":
                n = int(line)
                if n < 0: return None
                value = f.read(n)
                f.read(2)
                return value.decode()
            if kind == b"*":
                return [read() for _ in range(int(line))]
            raise RuntimeError("Invalid Redis response")
        return read()

STATE = (Path(args.state_file) if args.state_file else ROOT / "xyqg-core-service/src/main/resources/lua/core/state.lua").read_text(encoding="utf-8")
SALE = (ROOT / "xyqg-core-service/src/main/resources/lua/core/sale-plan.lua").read_text(encoding="utf-8")
RATE = (ROOT / "xyqg-redis-tool-framework/xyqg-redis-rate-limit-framework/src/main/resources/lua/tokenBucket.lua").read_text(encoding="utf-8")
TOKEN = (ROOT / "xyqg-redis-tool-framework/xyqg-redis-rate-limit-framework/src/main/resources/lua/seckill_access_token.lua").read_text(encoding="utf-8")
RECOVERY = (ROOT / "xyqg-core-service/src/main/resources/lua/core/recovery-permit.lua").read_text(encoding="utf-8")
NODE = {name: (ROOT / f"xyqg-id-generator-framework/src/main/resources/lua/id-node/{name}.lua").read_text(encoding="utf-8")
        for name in ["acquire", "renew", "release"]}

class CoreLuaTest(unittest.TestCase):
    def test_recovery_budget_is_shared_across_distinct_orders(self):
        base=f"test-recovery:{{dispatch}}:{uuid.uuid4()}:"
        budget=base+"budget"
        self.assertEqual("ALLOWED",cmd("EVAL",RECOVERY,2,budget,base+"one",1,1000))
        self.assertEqual("LIMITED",cmd("EVAL",RECOVERY,2,budget,base+"two",1,1000))
        self.assertEqual(0,cmd("EXISTS",base+"two"))
        cmd("DEL",budget,base+"one",base+"two")

    def test_recovery_duplicate_does_not_consume_another_budget_token(self):
        base=f"test-recovery:{{dispatch}}:{uuid.uuid4()}:";budget=base+"budget"
        self.assertEqual("ALLOWED",cmd("EVAL",RECOVERY,2,budget,base+"one",2,1000))
        self.assertEqual("COOLDOWN",cmd("EVAL",RECOVERY,2,budget,base+"one",2,1000))
        self.assertEqual("ALLOWED",cmd("EVAL",RECOVERY,2,budget,base+"two",2,1000))
        cmd("DEL",budget,base+"one",base+"two")

    def test_recovery_concurrent_instances_cannot_exceed_one_shared_token(self):
        base=f"test-recovery:{{dispatch}}:{uuid.uuid4()}:";budget=base+"budget"
        cmd("HSET",budget,"tokens",1,"at",int(time.time()*1000)+60000)
        with ThreadPoolExecutor(max_workers=8) as pool:
            results=list(pool.map(lambda n:cmd("EVAL",RECOVERY,2,budget,base+str(n),1,1000),range(24)))
        self.assertEqual(1,results.count("ALLOWED"));self.assertEqual(23,results.count("LIMITED"))
        cmd("DEL",budget,*[base+str(n) for n in range(24)])

    def test_recovery_cooldown_expires_without_reusing_inventory_fields(self):
        base=f"test-recovery:{{dispatch}}:{uuid.uuid4()}:";budget=base+"budget"
        self.assertEqual("ALLOWED",cmd("EVAL",RECOVERY,2,budget,base+"one",2,1000))
        cmd("PEXPIRE",base+"one",1);time.sleep(.02)
        self.assertEqual("ALLOWED",cmd("EVAL",RECOVERY,2,budget,base+"one",2,1000))
        cmd("DEL",budget,base+"one")

    def test_recovery_invalid_configuration_writes_nothing(self):
        base=f"test-recovery:{{dispatch}}:{uuid.uuid4()}:"
        self.assertEqual("INVALID",cmd("EVAL",RECOVERY,2,base+"budget",base+"one",0,1000))
        self.assertEqual(0,cmd("EXISTS",base+"budget",base+"one"))

    def setUp(self):
        prefix = f"test-core:{uuid.uuid4()}:{{42}}:"
        self.keys = [prefix + s for s in ["stock", "claims", "reservations", "pending", "wait:queue", "wait:members", "wait:state", "wait:sequence", "sale:plan"]]
        self.rate = [prefix + s for s in ["activity", "user", "ip"]]
        self.token = prefix + "token"
        cmd("SET", self.keys[0], 1)
        now=int(time.time()*1000)
        cmd("SET",self.keys[8],json.dumps(dict(state="ACTIVE",version=1,beginMs=now-60000,endMs=now+60000,status=1)))

    def tearDown(self):
        cmd("DEL", *self.keys, *self.rate, self.token)

    def reserve(self, user=1001, order=9007199254740993):
        now = int(time.time()*1000)
        r = dict(userId=str(user), orderId=str(order), traceId=str(order+1000),
                 voucherId="42", quantity=1, reservedAtMs=now)
        return json.loads(cmd("EVAL", STATE, 9, *self.keys, "reserve", json.dumps(r),
                              now-10000, now+60000, 1, 120, 10000))

    def settle(self, r, target="RELEASED"):
        return json.loads(cmd("EVAL", STATE, 9, *self.keys, "settle", json.dumps(r), target, "", 120))["code"]

    def test_concurrent_users_cannot_oversell(self):
        cmd("SET", self.keys[0], 17)
        with ThreadPoolExecutor(max_workers=20) as pool:
            results = list(pool.map(lambda i: self.reserve(i, 9007199254741000+i), range(100)))
        self.assertEqual(17, sum(x["code"] == "RESERVED" for x in results))
        self.assertEqual("0", cmd("GET", self.keys[0]))
        self.assertEqual(17, cmd("HLEN", self.keys[1]))

    def test_same_user_retries_recover_original_snowflake_without_rounding(self):
        with ThreadPoolExecutor(max_workers=16) as pool:
            results = list(pool.map(lambda i: self.reserve(1001, 9007199254740993+i), range(64)))
        self.assertEqual(1, sum(x["code"] == "RESERVED" for x in results))
        ids = {x["reservation"]["orderId"] for x in results}
        self.assertEqual(1, len(ids))
        self.assertEqual("0", cmd("GET", self.keys[0]))

    def test_release_response_lost_and_many_retries_refund_once(self):
        r = self.reserve()["reservation"]
        self.assertEqual("9007199254740993", r["orderId"])
        with ThreadPoolExecutor(max_workers=16) as pool:
            results = list(pool.map(lambda _: self.settle(r), range(64)))
        self.assertEqual({"DONE"}, set(results))
        self.assertEqual("1", cmd("GET", self.keys[0]))
        self.assertEqual(0, cmd("ZCARD", self.keys[3]))

    def test_confirmed_reservation_cannot_be_released(self):
        r = self.reserve()["reservation"]
        self.assertEqual("DONE", self.settle(r, "CONFIRMED"))
        self.assertEqual("CONFLICT", self.settle(r))
        self.assertEqual("0", cmd("GET", self.keys[0]))

    def test_old_release_does_not_delete_new_claim(self):
        old = self.reserve()["reservation"]
        self.settle(old)
        new = self.reserve(order=9007199254750993)["reservation"]
        self.assertEqual("DONE", self.settle(old))
        self.assertEqual(new["traceId"], cmd("HGET", self.keys[1], "1001"))
        self.assertEqual("0", cmd("GET", self.keys[0]))

    def test_missing_stock_or_trace_never_guesses_a_refund(self):
        r = self.reserve()["reservation"]
        cmd("DEL", self.keys[0])
        self.assertEqual("STOCK_MISSING", self.settle(r))
        self.assertEqual("RESERVED", json.loads(cmd("HGET", self.keys[2], r["traceId"]))["status"])
        cmd("HDEL", self.keys[2], r["traceId"])
        self.assertEqual("MISSING", self.settle(r))
        self.assertIsNone(cmd("GET", self.keys[0]))

    def test_owner_mismatch_cannot_refund(self):
        r = self.reserve()["reservation"]
        r["orderId"] = "999"
        self.assertEqual("CONFLICT", self.settle(r))
        self.assertEqual("0", cmd("GET", self.keys[0]))

    def test_ip_rejection_consumes_none_of_the_three_buckets(self):
        t = cmd("TIME")
        now = int(t[0])*1000 + int(t[1])//1000
        for key, balance in zip(self.rate, [10, 3, 0]):
            cmd("HSET", key, "tokens", balance, "last_ms", now)
        before = [cmd("HGETALL", k) for k in self.rate]
        self.assertEqual(10007, cmd("EVAL", RATE, 3, *self.rate, 1000000000, 10, 1000000000, 3, 1000000000, 1))
        self.assertEqual(before, [cmd("HGETALL", k) for k in self.rate])

    def test_allowed_request_consumes_all_three_buckets(self):
        self.assertEqual(0, cmd("EVAL", RATE, 3, *self.rate, 100000, 10, 100000, 3, 100000, 2))
        self.assertEqual(["9", "2", "1"], [cmd("HGET", k, "tokens") for k in self.rate])

    def test_one_credential_is_consumed_once(self):
        cmd("SET", self.token, "T1", "EX", 30)
        with ThreadPoolExecutor(max_workers=16) as pool:
            results = list(pool.map(lambda _: cmd("EVAL", TOKEN, 1, self.token, "T1"), range(32)))
        self.assertEqual(1, sum(results))

    def restore(self, r):
        return json.loads(cmd("EVAL", STATE, 9, *self.keys, "restore", json.dumps(r), 10000))["code"]

    def test_restore_pending_is_idempotent_and_does_not_reserve_again(self):
        r = self.reserve()["reservation"]
        cmd("ZREM", self.keys[3], r["traceId"])
        self.assertEqual("DONE", self.restore(r))
        self.assertEqual("DONE", self.restore(r))
        self.assertEqual(1, cmd("ZCARD", self.keys[3]))
        self.assertEqual("0", cmd("GET", self.keys[0]))
        self.assertEqual(1, cmd("HLEN", self.keys[2]))

    def test_restore_cannot_resurrect_confirmed_reservation(self):
        r = self.reserve()["reservation"]
        self.assertEqual("DONE", self.settle(r, "CONFIRMED"))
        self.assertEqual("TERMINAL", self.restore(r))
        self.assertEqual(0, cmd("ZCARD", self.keys[3]))
        self.assertEqual("0", cmd("GET", self.keys[0]))

    def test_restore_races_with_repeated_release_without_resurrecting_work(self):
        r = self.reserve()["reservation"]
        cmd("ZREM", self.keys[3], r["traceId"])
        with ThreadPoolExecutor(max_workers=16) as pool:
            list(pool.map(lambda i: self.restore(r) if i % 2 else self.settle(r), range(64)))
        self.assertEqual("1", cmd("GET", self.keys[0]))
        self.assertEqual(0, cmd("ZCARD", self.keys[3]))
        self.assertEqual("RELEASED", json.loads(cmd("HGET", self.keys[2], r["traceId"]))["status"])

    def test_restore_rejects_conflicting_identity(self):
        r = self.reserve()["reservation"]
        cmd("ZREM", self.keys[3], r["traceId"])
        r["userId"] = "9999"
        self.assertEqual("CONFLICT", self.restore(r))
        self.assertEqual(0, cmd("ZCARD", self.keys[3]))
        self.assertEqual("0", cmd("GET", self.keys[0]))

    def test_released_stale_claim_cleanup_never_refunds_twice_or_deletes_new_claim(self):
        r = self.reserve()["reservation"]
        self.settle(r)
        cmd("HSET", self.keys[1], r["userId"], r["traceId"])
        self.assertEqual("DONE", self.settle(r))
        self.assertIsNone(cmd("HGET", self.keys[1], r["userId"]))
        cmd("HSET", self.keys[1], r["userId"], "NEW_TRACE")
        self.assertEqual("DONE", self.settle(r))
        self.assertEqual("NEW_TRACE", cmd("HGET", self.keys[1], r["userId"]))
        self.assertEqual("1", cmd("GET", self.keys[0]))

    def test_restore_never_creates_missing_stock(self):
        r = self.reserve()["reservation"]
        cmd("DEL", self.keys[0])
        cmd("ZREM", self.keys[3], r["traceId"])
        self.assertEqual("STOCK_MISSING", self.restore(r))
        self.assertIsNone(cmd("GET", self.keys[0]))
        self.assertEqual(0, cmd("ZCARD", self.keys[3]))

    def test_invalid_stock_stops_admission_without_partial_reservation(self):
        for value in ["-1", "1.5", "2147483648", "01", "1.0", "1e2", "+1"]:
            cmd("SET", self.keys[0], value)
            self.assertEqual("STOCK_INVALID", self.reserve()["code"])
            self.assertEqual(value, cmd("GET", self.keys[0]))
            self.assertEqual(0, cmd("HLEN", self.keys[1]))
            self.assertEqual(0, cmd("HLEN", self.keys[2]))
            self.assertEqual(0, cmd("ZCARD", self.keys[3]))

    def test_hash_field_trace_mismatch_can_never_refund_repeatedly(self):
        r = self.reserve()["reservation"]
        corrupt = dict(r, traceId=str(int(r["traceId"]) + 1))
        cmd("HSET", self.keys[2], r["traceId"], json.dumps(corrupt))
        for _ in range(3):
            self.assertEqual("CONFLICT", self.settle(r))
            self.assertEqual("CONFLICT", self.settle(r, "CONFIRMED"))
        self.assertEqual("0", cmd("GET", self.keys[0]))
        self.assertEqual(1, cmd("HLEN", self.keys[2]))
        self.assertEqual("RESERVED", json.loads(cmd("HGET", self.keys[2], r["traceId"]))["status"])
        self.assertEqual(1, cmd("ZCARD", self.keys[3]))
        self.assertEqual("BROKEN", self.reserve()["code"])

    def test_release_checks_dates_voucher_and_quantity_before_writes(self):
        r = self.reserve()["reservation"]
        for field, value in [("voucherId", "43"), ("quantity", 2), ("reservedAtMs", r["reservedAtMs"]+1), ("validUntilMs", r["validUntilMs"]+1)]:
            self.assertEqual("CONFLICT", self.settle(dict(r, **{field: value})))
            self.assertEqual("0", cmd("GET", self.keys[0]))
        self.assertEqual("DONE", self.settle(r))
        self.assertEqual("1", cmd("GET", self.keys[0]))

    def test_invalid_inventory_is_not_masked_by_release_or_restore(self):
        r = self.reserve()["reservation"]
        before = cmd("HGET", self.keys[2], r["traceId"])
        for value in ["-1", "1.5", "01", "1e2", "+1", "2147483648"]:
            cmd("SET", self.keys[0], value)
            self.assertEqual("STOCK_INVALID", self.settle(r))
            self.assertEqual("STOCK_INVALID", self.restore(r))
            self.assertEqual(value, cmd("GET", self.keys[0]))
            self.assertEqual(before, cmd("HGET", self.keys[2], r["traceId"]))
            self.assertEqual(r["traceId"], cmd("HGET", self.keys[1], r["userId"]))
        cmd("SET", self.keys[0], "2147483647")
        self.assertEqual("STOCK_INVALID", self.settle(r))
        self.assertEqual("2147483647", cmd("GET", self.keys[0]))

    def test_late_wrongtype_cannot_partially_decrement_or_release(self):
        for index in [1, 2, 3]:
            cmd("DEL", *self.keys);cmd("SET", self.keys[0], 1);cmd("SET", self.keys[index], "bad-type")
            self.assertEqual("BROKEN", self.reserve()["code"])
            self.assertEqual("1", cmd("GET", self.keys[0]))
        cmd("DEL", *self.keys);cmd("SET", self.keys[0], 1)
        now=int(time.time()*1000)
        cmd("SET",self.keys[8],json.dumps(dict(state="ACTIVE",version=1,beginMs=now-60000,endMs=now+60000,status=1)))
        r = self.reserve()["reservation"]
        cmd("DEL", self.keys[3]);cmd("SET", self.keys[3], "bad-type")
        self.assertEqual("CONFLICT", self.settle(r))
        self.assertEqual("CONFLICT", self.restore(r))
        self.assertEqual("0", cmd("GET", self.keys[0]))
        self.assertEqual("RESERVED", json.loads(cmd("HGET", self.keys[2], r["traceId"]))["status"])


class WaitlistLuaTest(unittest.TestCase):
    tearDown = CoreLuaTest.tearDown
    reserve = CoreLuaTest.reserve
    settle = CoreLuaTest.settle
    def setUp(self):
        CoreLuaTest.setUp(self)
        self.original = self.reserve()["reservation"]
    def operation(self, name, *arguments):
        return json.loads(cmd("EVAL", STATE, 9, *self.keys, name, *arguments))
    def policy(self, **overrides):
        now = int(time.time()*1000)
        return dict(beginMs=now-60000, endMs=now+60000, status=1, **overrides)
    def join(self, user=2002, order=9007199254800001, policy=None):
        entry=dict(userId=str(user),voucherId="42",registrationId=str(order+1000),orderId=str(order),traceId=str(order+1000))
        return self.operation("join", json.dumps(entry), json.dumps(policy or self.policy()), 1000)
    def finish(self, r=None, policy=None, target="RELEASED"):
        if policy:cmd("SET",self.keys[8],json.dumps(dict(state="ACTIVE",version=1,**policy)))
        return self.operation("settle", json.dumps(r or self.original), target, json.dumps(policy or self.policy()), 120)
    def allocate(self, policy=None):
        return self.operation("allocate", json.dumps(policy or self.policy()), 120, 10000)
    def cancel(self, user, registration):
        return self.operation("wait-cancel",user,registration)

    def test_duplicate_signup_has_one_ticket_and_does_not_reserve_stock(self):
        with ThreadPoolExecutor(max_workers=16) as pool:
            results=list(pool.map(lambda i:self.join(order=9007199254800001+i),range(64)))
        self.assertEqual(1,sum(x["code"]=="JOINED" for x in results))
        self.assertEqual(1,len({x["entry"]["registrationId"] for x in results}))
        self.assertEqual("0",cmd("GET",self.keys[0]));self.assertEqual(1,cmd("ZCARD",self.keys[5-1]))
        self.assertIsNone(cmd("HGET",self.keys[1],"2002"));self.assertEqual(1,cmd("HLEN",self.keys[2]))

    def test_available_stock_uses_direct_admission_and_existing_waiters_have_priority(self):
        cmd("SET",self.keys[0],1)
        self.assertEqual("STOCK_AVAILABLE",self.join()["code"])
        cmd("SET",self.keys[0],0);self.join();cmd("SET",self.keys[0],1)
        self.assertEqual("WAITLIST_REQUIRED",self.reserve(3003,9007199254900001)["code"])
        result=self.allocate();self.assertEqual("ALLOCATED",result["code"])
        self.assertEqual("2002",result["reservation"]["userId"]);self.assertEqual("0",cmd("GET",self.keys[0]))

    def test_release_transfers_exactly_one_unit_and_retries_never_allocate_the_next_waiter(self):
        first=self.join()["entry"];second=self.join(3003,9007199254900001)["entry"]
        result=self.finish();allocated=result["allocation"]
        self.assertEqual(first["orderId"],allocated["orderId"]);self.assertEqual("WAITLIST",allocated["source"])
        self.assertEqual(self.original["traceId"],allocated["handoffFromTraceId"])
        with ThreadPoolExecutor(max_workers=16) as pool:
            results=list(pool.map(lambda _:self.finish(),range(64)))
        self.assertEqual({"DONE"},{x["code"] for x in results});self.assertEqual("0",cmd("GET",self.keys[0]))
        self.assertEqual(1,cmd("ZCARD",self.keys[4]));self.assertEqual(2,cmd("HLEN",self.keys[2]))
        self.assertIsNone(cmd("HGET",self.keys[1],second["userId"]))

    def test_concurrent_allocators_preserve_fifo_and_cannot_oversell(self):
        entries=[self.join(2000+i,9007199254800001+i*10000)["entry"] for i in range(10)]
        cmd("SET",self.keys[0],3)
        with ThreadPoolExecutor(max_workers=20) as pool: results=list(pool.map(lambda _:self.allocate(),range(80)))
        allocations=[x["reservation"] for x in results if x["code"]=="ALLOCATED"]
        self.assertEqual(3,len(allocations));self.assertEqual({e["userId"] for e in entries[:3]},{r["userId"] for r in allocations})
        self.assertEqual(3,len({r["traceId"] for r in allocations}));self.assertEqual("0",cmd("GET",self.keys[0]))
        self.assertEqual(7,cmd("ZCARD",self.keys[4]))

    def test_cancel_before_allocation_removes_signup_without_touching_inventory(self):
        entry=self.join()["entry"]
        result=self.cancel(entry["userId"],entry["registrationId"])
        self.assertEqual("CANCELED",result["entry"]["status"]);self.assertEqual("0",cmd("GET",self.keys[0]))
        self.assertEqual("DONE",self.finish()["code"]);self.assertEqual("1",cmd("GET",self.keys[0]))
        self.assertEqual(1,cmd("HLEN",self.keys[2]))

    def test_cancel_losing_to_allocation_returns_the_original_allocated_request(self):
        entry=self.join()["entry"];allocation=self.finish()["allocation"]
        result=self.cancel(entry["userId"],entry["registrationId"])
        self.assertEqual("RESERVED",result["entry"]["status"]);self.assertEqual(allocation["orderId"],result["entry"]["orderId"])
        self.assertEqual(allocation["traceId"],cmd("HGET",self.keys[1],entry["userId"]))
        self.assertEqual("0",cmd("GET",self.keys[0]))

    def test_cancel_and_allocate_race_never_reports_canceled_while_holding_a_new_claim(self):
        entry=self.join()["entry"];cmd("SET",self.keys[0],1)
        with ThreadPoolExecutor(max_workers=2) as pool:
            a=pool.submit(self.allocate);b=pool.submit(self.cancel,entry["userId"],entry["registrationId"]);a.result();b.result()
        state=self.operation("wait-current",entry["userId"])["entry"]
        if state["status"]=="CANCELED":
            self.assertIsNone(cmd("HGET",self.keys[1],entry["userId"]));self.assertEqual("1",cmd("GET",self.keys[0]))
        else:
            self.assertEqual("RESERVED",state["status"]);self.assertEqual(state["traceId"],cmd("HGET",self.keys[1],entry["userId"]))
            self.assertEqual("0",cmd("GET",self.keys[0]))

    def test_stale_cancel_cannot_remove_a_new_signup_or_jump_fifo(self):
        old=self.join()["entry"];self.cancel(old["userId"],old["registrationId"])
        next_entry=self.join(3003,9007199254900001)["entry"];new=self.join(order=9007199255000001)["entry"]
        result=self.cancel(old["userId"],old["registrationId"])
        self.assertEqual("STALE",result["code"]);self.assertEqual(new["registrationId"],result["entry"]["registrationId"])
        self.assertEqual(2,result["position"]);self.assertEqual(next_entry["userId"],self.finish()["allocation"]["userId"])

    def test_crash_after_lua_retains_original_ids_and_due_recovery_member(self):
        entry=self.join()["entry"];allocation=self.finish()["allocation"]
        due=self.operation("due",int(time.time()*1000)+1000,50)["traces"]
        self.assertIn(entry["traceId"],due);self.assertNotIn(self.original["traceId"],due)
        recovered=self.operation("get",entry["traceId"])["reservation"]
        self.assertEqual(allocation,recovered);self.assertEqual(entry["orderId"],recovered["orderId"])

    def test_expired_activity_cleans_waiters_and_returns_inventory_without_allocation(self):
        self.join();now=int(time.time()*1000)
        result=self.finish(policy=dict(beginMs=now-10000,endMs=now-1,status=1))
        self.assertNotIn("allocation",result);self.assertEqual("1",cmd("GET",self.keys[0]))
        self.assertEqual("EXPIRED",self.operation("wait-current",2002)["entry"]["status"])

    def test_confirmation_and_cancellation_update_only_the_matching_registration(self):
        self.join();allocated=self.finish()["allocation"]
        self.assertEqual("DONE",self.finish(allocated,target="CONFIRMED")["code"])
        self.assertEqual("CREATED",self.operation("wait-current",2002)["entry"]["status"])
        self.assertEqual("CONFLICT",self.finish(allocated)["code"]);self.assertEqual("0",cmd("GET",self.keys[0]))

    def test_cancelled_waitlist_reservation_transfers_to_the_next_user_once(self):
        self.join();self.join(3003,9007199254900001)
        first=self.finish()["allocation"];second=self.finish(first)["allocation"]
        self.assertEqual("3003",second["userId"]);self.assertEqual("CANCELED",self.operation("wait-current",2002)["entry"]["status"])
        for _ in range(3):self.finish(first)
        self.assertEqual("0",cmd("GET",self.keys[0]));self.assertEqual(3,cmd("HLEN",self.keys[2]))

    def test_queue_corruption_does_not_block_original_safe_release(self):
        entry=self.join()["entry"];cmd("DEL",self.keys[6]);cmd("SET",self.keys[6],"bad-type")
        result=self.finish();self.assertEqual("DONE",result["code"]);self.assertEqual("wait-state",result["queueError"])
        self.assertEqual("1",cmd("GET",self.keys[0]));self.assertEqual("BROKEN",self.reserve(3003,9007199254900001)["code"])
        self.assertEqual("CORRUPT",self.operation("queue-check")["code"])
        cmd("DEL",self.keys[6]);cmd("HSET",self.keys[6],entry["userId"],json.dumps(entry))
        self.assertEqual("ALLOCATED",self.allocate()["code"]);self.finish();self.assertEqual("0",cmd("GET",self.keys[0]))

    def test_missing_stock_never_discards_waiters_or_guesses_inventory(self):
        entry=self.join()["entry"];cmd("DEL",self.keys[0])
        self.assertEqual("STOCK_MISSING",self.finish()["code"]);self.assertEqual("STOCK_MISSING",self.allocate()["code"])
        self.assertEqual("WAITING",self.operation("wait-current",entry["userId"])["entry"]["status"])
        self.assertEqual("RESERVED",self.operation("get",self.original["traceId"])["reservation"]["status"])

    def test_corrupt_read_keys_are_typed_failures_not_raw_redis_errors(self):
        cmd("DEL",self.keys[0]);cmd("HSET",self.keys[0],"wrong","type")
        self.assertEqual({"code":"CORRUPT","role":"stock"},self.operation("stock"))
        self.assertEqual("CORRUPT",self.operation("snapshot",self.original["traceId"],1001)["code"])
        cmd("DEL",self.keys[2]);cmd("SET",self.keys[2],"wrong")
        self.assertEqual("CORRUPT",self.operation("scan",0,25)["code"])
        self.assertEqual("CORRUPT",self.operation("get",self.original["traceId"])["code"])

    def test_wrong_voucher_or_corrupt_waiter_identity_is_never_allocated(self):
        entry=self.join()["entry"];entry["voucherId"]="43";cmd("HSET",self.keys[6],entry["userId"],json.dumps(entry))
        result=self.finish();self.assertEqual("DONE",result["code"]);self.assertEqual("wait-state",result["queueError"])
        self.assertEqual("1",cmd("GET",self.keys[0]));self.assertIsNone(cmd("HGET",self.keys[1],entry["userId"]))


    def test_last_allocated_waiter_damage_has_a_distinct_terminal_error_and_stays_invalid(self):
        entry=self.join()["entry"];allocated=self.finish()["allocation"]
        cmd("HSET",self.keys[6],entry["userId"],'{"broken":true}')
        result=self.finish(allocated,target="CONFIRMED")
        self.assertEqual("DONE",result["code"]);self.assertEqual("wait-state",result["terminalError"])
        self.assertNotIn("queueError",result);self.assertEqual(0,self.operation("wait-count")["waiting"])
        self.assertEqual("OK",self.operation("queue-check")["code"])
        self.assertEqual("CORRUPT",self.operation("wait-terminal-check",json.dumps(allocated),"CONFIRMED")["code"])
        self.assertEqual("0",cmd("GET",self.keys[0]));self.assertEqual(0,cmd("ZCARD",self.keys[3]))

    def test_terminal_check_is_read_only_and_requires_the_matching_terminal_status(self):
        entry=self.join()["entry"];allocated=self.finish()["allocation"]
        before=cmd("HGET",self.keys[6],entry["userId"])
        self.finish(allocated,target="CONFIRMED")
        confirmed=cmd("HGET",self.keys[6],entry["userId"])
        self.assertEqual("OK",self.operation("wait-terminal-check",json.dumps(allocated),"CONFIRMED")["code"])
        self.assertEqual(confirmed,cmd("HGET",self.keys[6],entry["userId"]))
        cmd("HSET",self.keys[6],entry["userId"],before)
        self.assertEqual("CORRUPT",self.operation("wait-terminal-check",json.dumps(allocated),"CONFIRMED")["code"])
        self.assertEqual(before,cmd("HGET",self.keys[6],entry["userId"]))

    def test_terminal_check_does_not_treat_a_missing_entry_as_a_resolved_issue(self):
        self.join();allocated=self.finish()["allocation"];self.finish(allocated,target="CONFIRMED")
        cmd("HDEL",self.keys[6],allocated["userId"])
        self.assertEqual("CORRUPT",self.operation("wait-terminal-check",json.dumps(allocated),"CONFIRMED")["code"])

    def test_canceled_terminal_check_accepts_a_valid_new_registration_without_overwriting_it(self):
        self.join();allocated=self.finish()["allocation"];self.finish(allocated)
        self.assertEqual("RESERVED",self.reserve(3003,9007199254900001)["code"])
        current=self.join(order=9007199255000001)["entry"]
        before=cmd("HGET",self.keys[6],current["userId"])
        self.assertEqual("OK",self.operation("wait-terminal-check",json.dumps(allocated),"RELEASED")["code"])
        self.finish(allocated)
        self.assertEqual(before,cmd("HGET",self.keys[6],current["userId"]))
        self.assertEqual(current["registrationId"],self.operation("wait-current",current["userId"])["entry"]["registrationId"])

    def test_terminal_check_validates_the_replacement_membership_and_identity(self):
        self.join();allocated=self.finish()["allocation"];self.finish(allocated)
        self.reserve(3003,9007199254900001);current=self.join(order=9007199255000001)["entry"]
        cmd("SREM",self.keys[5],current["userId"])
        self.assertEqual("CORRUPT",self.operation("wait-terminal-check",json.dumps(allocated),"RELEASED")["code"])
        cmd("SADD",self.keys[5],current["userId"]);current["orderId"]=allocated["orderId"]
        cmd("HSET",self.keys[6],current["userId"],json.dumps(current))
        self.assertEqual("CORRUPT",self.operation("wait-terminal-check",json.dumps(allocated),"RELEASED")["code"])

    def test_terminal_check_wrong_key_type_is_a_typed_failure_without_writes(self):
        self.join();allocated=self.finish()["allocation"];self.finish(allocated,target="CONFIRMED")
        cmd("DEL",self.keys[6]);cmd("SET",self.keys[6],"bad-type")
        self.assertEqual({"code":"CORRUPT","role":"wait-state"},self.operation("wait-terminal-check",json.dumps(allocated),"CONFIRMED"))
        self.assertEqual("0",cmd("GET",self.keys[0]));self.assertEqual("CONFIRMED",self.operation("get",allocated["traceId"])["reservation"]["status"])

class SalePlanLuaTest(unittest.TestCase):
    setUp=CoreLuaTest.setUp
    tearDown=CoreLuaTest.tearDown
    reserve=CoreLuaTest.reserve
    settle=CoreLuaTest.settle
    def plan(self, state="ACTIVE", version=1):
        now=int(time.time()*1000)
        return dict(state=state,version=version,beginMs=now+3600000,endMs=now+7200000,status=1,owner="test")
    def evaluate(self, operation, expected, target):
        return cmd("EVAL",SALE,4,self.keys[8],self.keys[1],self.keys[2],self.keys[4],operation,expected,json.dumps(target))
    def test_latest_plan_blocks_a_stale_cached_opening_time(self):
        p=self.plan();cmd("SET",self.keys[8],json.dumps(p))
        self.assertEqual("NOT_STARTED",self.reserve()["code"]);self.assertEqual("1",cmd("GET",self.keys[0]))
    def test_changing_plan_closes_admission_until_committed_plan_is_activated(self):
        p=self.plan();cmd("SET",self.keys[8],json.dumps(p));changed=dict(p,state="CHANGING")
        self.assertEqual("OK",self.evaluate("begin","",changed));self.assertEqual("PLAN_UNAVAILABLE",self.reserve()["code"])
        expected=cmd("GET",self.keys[8]);new=dict(p,version=2,beginMs=p["beginMs"]+3600000,endMs=p["endMs"]+3600000)
        self.assertEqual("OK",self.evaluate("activate",expected,new));self.assertEqual("NOT_STARTED",self.reserve()["code"])
    def test_a_stale_sync_cannot_reopen_a_new_change_gate(self):
        p=self.plan();raw=json.dumps(p);cmd("SET",self.keys[8],raw)
        self.assertEqual("OK",self.evaluate("begin","",dict(p,state="CHANGING")))
        self.assertEqual("STALE",self.evaluate("activate",raw,p));self.assertEqual("CHANGING",json.loads(cmd("GET",self.keys[8]))["state"])
    def test_rollback_can_reopen_the_original_committed_version(self):
        p=self.plan();cmd("SET",self.keys[8],json.dumps(p));self.evaluate("begin","",dict(p,state="CHANGING"))
        self.assertEqual("OK",self.evaluate("activate",cmd("GET",self.keys[8]),p));self.assertEqual(1,json.loads(cmd("GET",self.keys[8]))["version"])
    def test_competing_reschedules_have_one_gate_owner(self):
        p=self.plan();cmd("SET",self.keys[8],json.dumps(p))
        with ThreadPoolExecutor(max_workers=8) as pool:results=list(pool.map(lambda i:self.evaluate("begin","",dict(p,state="CHANGING",owner=str(i))),range(16)))
        self.assertEqual(1,results.count("OK"));self.assertEqual(15,results.count("BUSY"))
    def test_existing_accepted_history_prevents_rescheduling(self):
        self.reserve();p=self.plan();cmd("SET",self.keys[8],json.dumps(p))
        self.assertEqual("ACCEPTED",self.evaluate("begin","",dict(p,state="CHANGING")))
        self.assertEqual("ACTIVE",json.loads(cmd("GET",self.keys[8]))["state"])
    def test_missing_or_wrongtype_gate_never_deducts_new_inventory(self):
        cmd("DEL",self.keys[8]);self.assertEqual("PLAN_UNAVAILABLE",self.reserve()["code"])
        cmd("HSET",self.keys[8],"bad","type");self.assertEqual("CORRUPT",self.evaluate("begin","",self.plan("CHANGING")))
        self.assertEqual("PLAN_UNAVAILABLE",self.reserve()["code"]);self.assertEqual("1",cmd("GET",self.keys[0]))
    def test_plan_outage_does_not_lose_an_existing_request_or_block_safe_release(self):
        first=self.reserve()["reservation"];cmd("DEL",self.keys[8]);again=self.reserve()
        self.assertEqual("EXISTING",again["code"]);self.assertEqual(first["orderId"],again["reservation"]["orderId"])
        self.assertEqual("DONE",self.settle(first));self.assertEqual("1",cmd("GET",self.keys[0]))
    def test_old_plan_version_cannot_overwrite_a_newer_active_plan(self):
        p=self.plan(version=2);raw=json.dumps(p);cmd("SET",self.keys[8],raw)
        self.assertEqual("STALE",self.evaluate("activate",raw,dict(p,version=1)));self.assertEqual(raw,cmd("GET",self.keys[8]))

class NodeLeaseLuaTest(unittest.TestCase):
    def setUp(self):
        prefix = f"test-id:{{{uuid.uuid4()}}}:"
        self.keys = [prefix + "owner", prefix + "timestamp-fence"]
    def tearDown(self):
        cmd("DEL", *self.keys)
    def evaluate(self, name, token="A", argument=30000):
        return cmd("EVAL", NODE[name], 2, *self.keys, token, argument)

    def test_sixty_four_concurrent_startups_have_one_owner(self):
        with ThreadPoolExecutor(max_workers=16) as pool:
            grants = list(pool.map(lambda i: self.evaluate("acquire", str(i)), range(64)))
        self.assertEqual(1, sum(grant[0] for grant in grants))
        self.assertTrue(0 < cmd("PTTL", self.keys[0]) <= 30000)

    def test_wrong_owner_cannot_renew_release_or_lower_fence(self):
        first = self.evaluate("acquire")
        self.assertEqual(0, self.evaluate("renew", "B"))
        self.assertEqual(0, self.evaluate("release", "B", 0))
        self.assertEqual("A", cmd("GET", self.keys[0]))
        self.assertEqual(str(first[2]), cmd("GET", self.keys[1]))

    def test_clean_release_preserves_last_issued_timestamp(self):
        first = self.evaluate("acquire")
        issued = first[2] - 10000
        self.assertEqual(1, self.evaluate("release", argument=issued))
        second = self.evaluate("acquire", "B")
        self.assertEqual(issued + 1, second[1])
        self.assertEqual(0, self.evaluate("release", argument=0))
        self.assertEqual("B", cmd("GET", self.keys[0]))

    def test_expired_lease_keeps_full_timestamp_fence(self):
        first = self.evaluate("acquire")
        cmd("PEXPIRE", self.keys[0], 1)
        for _ in range(100):
            if not cmd("EXISTS", self.keys[0]): break
            time.sleep(.005)
        second = self.evaluate("acquire", "B")
        self.assertEqual(1, second[0]);self.assertEqual(first[2] + 1, second[1])

    def test_renewal_extends_owner_and_never_decreases_fence(self):
        first = self.evaluate("acquire")
        self.assertGreaterEqual(self.evaluate("renew"), first[2])
        self.assertTrue(0 < cmd("PTTL", self.keys[0]) <= 30000)

    def test_missing_or_corrupt_fence_fails_closed(self):
        cmd("SET", self.keys[1], "broken")
        with self.assertRaises(RuntimeError): self.evaluate("acquire")
        self.assertIsNone(cmd("GET", self.keys[0]))
        cmd("DEL", self.keys[1]);self.evaluate("acquire");cmd("DEL", self.keys[1])
        self.assertEqual(0, self.evaluate("renew"))

if __name__ == "__main__":
    work = Path(args.work_dir) if args.work_dir else ROOT / ".work/redis/test-run"
    work.mkdir(parents=True, exist_ok=True)
    with (work / "redis.log").open("wb") as output:
        process = subprocess.Popen([str(Path(args.redis_server).resolve()), "--bind", "127.0.0.1",
            "--port", str(PORT), "--save", "", "--appendonly", "no"], cwd=work,
            stdout=output, stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            for _ in range(100):
                try:
                    if cmd("PING") == "PONG": break
                except OSError: time.sleep(.05)
            else: raise RuntimeError("Disposable Redis failed to start")
            suite = unittest.TestSuite(unittest.defaultTestLoader.loadTestsFromTestCase(cls)
                                       for cls in [CoreLuaTest, WaitlistLuaTest, SalePlanLuaTest, NodeLeaseLuaTest])
            result = unittest.TextTestRunner(verbosity=2).run(suite)
            raise SystemExit(0 if result.wasSuccessful() else 1)
        finally:
            process.terminate()
            process.wait(timeout=10)
