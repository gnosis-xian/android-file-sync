"""本地 WebDAV 测试服务器，用于端到端验证备份链路。

启动后监听 0.0.0.0:8099，模拟器通过 10.0.2.2:8099 访问。
账号 wbuser / wbpass，采用 Basic + Digest 双支持，根目录为 tools/webdav_root。
"""
import os
import sys

from cheroot import wsgi
from wsgidav.wsgidav_app import WsgiDAVApp

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "webdav_root")
os.makedirs(ROOT, exist_ok=True)

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8099

config = {
    "host": "0.0.0.0",
    "port": PORT,
    "provider_mapping": {"/": ROOT},
    "simple_dc": {"user_mapping": {"*": {"wbuser": {"password": "wbpass"}}}},
    "http_authenticator": {
        "accept_basic": True,
        "accept_digest": True,
        "default_to_digest": False,
    },
    "verbose": 1,
    "logging": {"enable_loggers": []},
    "property_manager": True,
    "lock_storage": True,
    "dir_browser": {"enable": False},
}

app = WsgiDAVApp(config)
server = wsgi.Server(bind_addr=("0.0.0.0", PORT), wsgi_app=app)
print(f"WEBDAV_LISTENING on 0.0.0.0:{PORT} root={ROOT}", flush=True)
try:
    server.start()
except KeyboardInterrupt:
    server.stop()
