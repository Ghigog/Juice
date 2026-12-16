"""A stand-in for the Groq API on the CI runner, so the coach chat can be filmed without a real key.
The emulator reaches it at 10.0.2.2:8765. It answers /models (the key check) and scripted coach replies."""
import json
from http.server import BaseHTTPRequestHandler, HTTPServer

REPLIES = [
    "[excited] Three runs a week? Now that's the spirit, partner! What time of day do your legs like best?",
    "[happy] Mornings it is. I'll keep you honest like a rooster at dawn!",
    "[cheeky] Don't you go hidin' from me now.",
]
count = 0


class H(BaseHTTPRequestHandler):
    def _send(self, body):
        data = json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self._send({"object": "list", "data": [{"id": "promo"}]})

    def do_POST(self):
        global count
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        text = REPLIES[min(count, len(REPLIES) - 1)]
        count += 1
        print("reply", count, flush=True)
        self._send({"choices": [{"message": {"role": "assistant", "content": text}}]})


HTTPServer(("0.0.0.0", 8765), H).serve_forever()
