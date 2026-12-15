"""Generate a Kotlin replay from the same scenario table used by the device harness."""
from matrix import SCEN
import json

def kotlin(value):
    return json.dumps(value, ensure_ascii=False).replace("$", "\\$")

print("""package app.balltracker
fun main() {
  fun expect(q: String, home: Boolean, steps: List<List<String>>) {
    val recipe = Recipes.find(q)
    val route = Intents.resolve(q)
    val apps = recipe?.let { listOf(it.appLabel) } ?: route?.appKeys.orEmpty()
    val hops = recipe?.steps?.map { it.targets } ?: route?.hops.orEmpty()
    val path = if (home) listOf(apps) + hops else hops
    steps.forEachIndexed { i, options ->
        check(path.getOrNull(i)?.any { it in options } == true) { "$q step $i expected $options got $path" }
    }
  }""")
for _, start, q, chain, _ in SCEN:
    steps = ", ".join("listOf(" + ", ".join(map(kotlin, hop)) + ")" for hop in chain)
    print(f'  expect({kotlin(q)}, {str(start=="home").lower()}, listOf({steps}))')
print(f'  println("PASS: {len(SCEN)} matrix route definitions (offline)")')
print("}")
