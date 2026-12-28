"""Holds every question the app has asked Claude during the test against the types of Anthropic's own library."""
import collections
import json
import sys

import anthropic
from anthropic.types import message_create_params as p
from pydantic import TypeAdapter

shape = TypeAdapter(p.MessageCreateParamsStreaming)
fields = set(p.MessageCreateParamsStreaming.__annotations__) | set(p.MessageCreateParamsBase.__annotations__)
bad = collections.Counter()
n = longest = 0
for name in sys.argv[1:]:
    for line in open(name, encoding="utf8"):
        r = json.loads(line)
        n += 1
        longest = max(longest, len(line))
        for k in set(r) - fields:
            bad[f"no such field: {k}"] += 1
        try:
            shape.validate_python(r)
        except Exception as e:
            bad[str(e)[:500]] += 1
print(f"{n} questions to Claude checked against anthropic {anthropic.__version__}, {len(bad)} problems, the longest has {longest // 1024} KB")
for k, v in bad.most_common(12):
    print("CLAUDE SCHEMA PROBLEM", v, "times:", k)
sys.exit(1 if bad or not n else 0)
