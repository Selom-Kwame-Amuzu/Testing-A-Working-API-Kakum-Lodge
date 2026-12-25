"""Generate standalone JSON Schemas from the pinned OpenAPI contract.

Usage (from repository root):
    python api-tests/tools/generate_schemas.py

Reads:  openapi.json (the contract snapshot for the API commit under test)
Writes: api-tests/src/test/resources/contract/openapi.json
        api-tests/src/test/resources/schemas/<Schema>.schema.json

The generated component schemas inline local $refs, while the list-wrapper
schemas reference the corresponding item schema with a relative $ref. They are
used by REST Assured's JSON Schema validation. OpenAPI's default "additional
properties are allowed" behaviour is preserved, so additive fields such as
future seasonal pricing do not break unrelated contract tests.

The springdoc-generated OpenAPI snapshot omits a few constraints the
application actually enforces (Bean Validation) or guarantees in its response
DTOs; CONTRACT_OVERRIDES tightens the generated schemas to match that contract
without editing the pinned root openapi.json.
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

# Fields the API contract guarantees on responses (and that Bean Validation
# enforces on requests). springdoc omits some of these from ``required``.
REQUIRED_FIELDS = {
    "ApiError": ["timestamp", "status", "error", "message", "fields"],
    "CabinResponse": ["id", "name", "sleeps", "nightlyRate"],
    "BookingResponse": [
        "id",
        "cabinId",
        "checkIn",
        "checkOut",
        "guests",
        "guestName",
        "phone",
    ],
    "PriceQuoteResponse": ["cabinId", "from", "to", "nights", "total", "nightlyRates"],
    "NightlyRateResponse": ["date", "rate"],
    "BookingHistoryResponse": [
        "eventId",
        "bookingId",
        "type",
        "occurredAt",
        "booking",
        "priceQuote",
    ],
}

# @NotBlank fields must have a minimum length of 1, not the springdoc default 0.
MIN_LENGTH_OVERRIDES = {
    ("CabinRequest", "name"): 1,
    ("BookingRequest", "guestName"): 1,
    ("CreateBookingRequest", "guestName"): 1,
}

# Avoid duplicating the configurable booking.max-stay-nights value in the schema.
DESCRIPTION_OVERRIDES = {
    ("CreateBookingRequest", "checkOut"): (
        "Check-out date (exclusive), must be after check-in and within the "
        "configured maximum stay (booking.max-stay-nights)"
    ),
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


def apply_contract_overrides(components):
    """Return a copy of the component schemas with omitted constraints restored."""
    components = copy.deepcopy(components)
    for name, fields in REQUIRED_FIELDS.items():
        schema = components[name]
        required = list(schema.get("required", []))
        for field in fields:
            if field not in required:
                required.append(field)
        schema["required"] = required

    for (name, prop), min_length in MIN_LENGTH_OVERRIDES.items():
        components[name]["properties"][prop]["minLength"] = min_length

    for (name, prop), description in DESCRIPTION_OVERRIDES.items():
        components[name]["properties"][prop]["description"] = description

    return components


def main():
    doc = json.loads((ROOT / "openapi.json").read_text(encoding="utf-8"))
    CONTRACT.mkdir(parents=True, exist_ok=True)
    SCHEMAS.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ROOT / "openapi.json", CONTRACT / "openapi.json")

    components = apply_contract_overrides(doc["components"]["schemas"])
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
            "items": {"$ref": f"{item_name}.schema.json"},
        }
        (SCHEMAS / f"{list_name}.schema.json").write_text(
            json.dumps(schema, indent=2) + "\n", encoding="utf-8"
        )

    print(f"Generated {len(generated) + len(LIST_SCHEMAS)} schemas in {SCHEMAS}")


if __name__ == "__main__":
    main()
