"""Offline latency of an independent stream while another reader pauses for 700 ms."""
from pathlib import Path
import socket
import statistics
import sys
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "lab/linux"))
from test_tunnel import TunnelTest, frame, read


def measure(blocked):
    case = TunnelTest()
    case.setUp()
    try:
        local, slow = case.pair()
        slow.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8192)
        local.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 8192)
        case.proxy.accept(local)
        host = b"chatgpt.com:443"
        slow.sendall(b"CONNECT " + host + b" HTTP/1.1\r\n\r\n")
        case.assertEqual(read(case.peer, 7 + len(host)), frame(1, 1, host))
        case.peer.sendall(frame(2, 1))
        case.assertIn(b"200", slow.recv(256))
        fast, other = case.open(b"api.openai.com:443")
        payload = (frame(3, 1, b"x" * 16384) * (5 if blocked else 0)
                   + frame(3, other, b"ok"))
        timer = threading.Timer(0.7, slow.close)
        timer.start()
        try:
            start = time.perf_counter_ns()
            case.peer.sendall(payload)
            case.assertEqual(read(fast, 2), b"ok")
            return (time.perf_counter_ns() - start) / 1e6
        finally:
            timer.cancel()
            timer.join()
    finally:
        case.doCleanups()


if __name__ == "__main__":
    for blocked in (False, True):
        samples = [round(measure(blocked), 3) for _ in range(5)]
        print("slow" if blocked else "control", samples, "median ms", statistics.median(samples))
