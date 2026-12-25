"""Generate standalone JSON Schemas from the pinned OpenAPI contract.

Usage (from repository root):
    python api-tests/tools/generate_schemas.py

Reads:  openapi.json (the contract snapshot for the API commit under test)
Writes: api-tests/src/test/resources/contract/openapi.json
        api-tests/src/test/resources/schemas/<Schema>.schema.json

The generated schemas are self-contained (local $refs are inlined) and are used
by REST Assured's JSON Schema validation. OpenAPI's default "additional
properties are allowed" behaviour is preserved, so additive fields such as
future seasonal pricing do not break unrelated contract tests.
"""
import copy
import json
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RESOURCES = ROOT / "api-tests" / "src" / "test" / "resources"
SCHEMAS = RESOURCES / "schemas"
CONTRACT = RESOURCES / "contract"
DRAFT = "https://json-schema.org/draft/2020-12/schema"

# Response schemas used by the suite, plus array wrappers for list endpoints.
LIST_SCHEMAS = {
    "CabinResponseList": "CabinResponse",
    "BookingResponseList": "BookingResponse",
    "BookingHistoryResponseList": "BookingHistoryResponse",
}


def resolve_pointer(doc, ref):
    node = doc
    for part in ref.lstrip("#/").split("/"):
        node = node[part]
    return node


def inline_refs(node, doc, seen):
    if isinstance(node, list):
        return [inline_refs(item, doc, seen) for item in node]
    if not isinstance(node, dict):
        return node

    if "$ref" in node:
        ref = node["$ref"]
        if ref in seen:
            raise ValueError(f"Recursive schema reference not supported: {ref}")
        target = inline_refs(resolve_pointer(doc, ref), doc, seen | {ref})
        description = node.get("description")
        sibling_type = node.get("type")
        if sibling_type == "null":
            # OpenAPI 3.1 nullable pattern emitted by springdoc: {"type": "null", "$ref": "..."}
            result = {"anyOf": [target, {"type": "null"}]}
        else:
            result = copy.deepcopy(target)
        if description:
            result["description"] = description
        return result

    out = {}
    for key, value in node.items():
        if key in ("example", "examples", "nullable", "xml", "discriminator"):
            continue
        out[key] = inline_refs(value, doc, seen)
    return out


def main():
    doc = json.loads((ROOT / "openapi.json").read_text(encoding="utf-8"))
    CONTRACT.mkdir(parents=True, exist_ok=True)
    SCHEMAS.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ROOT / "openapi.json", CONTRACT / "openapi.json")

    components = doc["components"]["schemas"]
    generated = {}
    for name, schema in components.items():
        schema = inline_refs(schema, doc, set())
        schema = {"$schema": DRAFT, **schema}
        generated[name] = schema
        (SCHEMAS / f"{name}.schema.json").write_text(
            json.dumps(schema, indent=2) + "\n", encoding="utf-8"
        )

    for list_name, item_name in LIST_SCHEMAS.items():
        schema = {
            "$schema": DRAFT,
            "type": "array",
            "items": copy.deepcopy(generated[item_name]),
        }
        (SCHEMAS / f"{list_name}.schema.json").write_text(
            json.dumps(schema, indent=2) + "\n", encoding="utf-8"
        )

    print(f"Generated {len(generated) + len(LIST_SCHEMAS)} schemas in {SCHEMAS}")


if __name__ == "__main__":
    main()
