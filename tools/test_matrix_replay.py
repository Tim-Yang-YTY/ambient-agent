"""Run the host matrix against synthetic event streams without connecting to a phone."""
import unittest
from unittest.mock import patch
import matrix

class Replay(unittest.TestCase):
    def run_case(self, labels):
        def stream(_, callback):
            callback(dict(kind="screen", t=10))
            callback(dict(kind="ask.begin", t=1000))
            callback(dict(kind="guidance.scroll", t=1100))
            for i, label in enumerate(labels):
                callback(dict(kind="guidance.shown", t=1250+i*100, label=label,
                              bounds=[20,30,40,50], source="detour" if label=="首页" else "route"))
        with patch.multiple(matrix, stream=stream, start=lambda *_: None,
                            cmd=lambda *_: {"ok":True}, swipe=lambda *_: None),              patch.object(matrix.time,"sleep"), patch.object(matrix,"tap") as taps:
            result = matrix.run_one("demo","home","美团点外卖",[["美团"],["外卖"]],2)
            return result, taps.call_count

    def test_detour(self):
        result, taps = self.run_case(["美团","首页","外卖"])
        self.assertTrue(result["ok"])
        self.assertEqual((result["latency_ms"],result["path"],taps),(250,"scroll",2))

    def test_wrong_target(self):
        result, taps = self.run_case(["提交订单","美团","外卖"])
        self.assertFalse(result["ok"])
        self.assertEqual(taps,0)

    def test_missing_step(self):
        result, _ = self.run_case(["美团"])
        self.assertFalse(result["ok"])

if __name__ == "__main__":
    unittest.main()
