# patch_si.awk - LD_PRELOAD in children.carplay.envs von smartphone_integrator.json ergaenzen/entfernen.
# Variablen: hook=<pfad>  mode=add|remove  order=last|first
# Exit: 0 geaendert, 3 carplay-envs nicht gefunden, 4 nichts zu tun (schon/nicht vorhanden), 5 Layout unbekannt
BEGIN { inch = 0; incp = 0; done = 0; rc = 0 }
{
  line = $0
  if (line ~ /"children"[ \t]*:/) inch = 1
  if (inch && !incp && line ~ /^[ \t]*"carplay"[ \t]*:/) incp = 1
  if (incp && !done && line ~ /^[ \t]*"envs"[ \t]*:[ \t]*\[/) {
    done = 1
    if (line !~ /\][ \t]*,?[ \t]*$/) { rc = 5; print line; next }
    p = index(line, "\"LD_PRELOAD=")
    if (mode == "add") {
      if (index(line, hook) > 0) { rc = 4; print line; next }
      if (p > 0) {
        rest = substr(line, p + 1)
        q = index(rest, "\"")
        val = substr(rest, 1, q - 1)
        cur = substr(val, 12)
        if (order == "first") nv = "LD_PRELOAD=" hook ":" cur
        else nv = "LD_PRELOAD=" cur ":" hook
        line = substr(line, 1, p) nv substr(rest, q)
      } else {
        b = index(line, "[")
        after = substr(line, b + 1)
        # separator only when another element follows (empty array stays valid JSON)
        sep = (after ~ /^[ \t]*\]/) ? "" : ", "
        line = substr(line, 1, b) "\"LD_PRELOAD=" hook "\"" sep after
      }
      print line; next
    }
    if (mode == "remove") {
      if (index(line, hook) == 0 || p == 0) { rc = 4; print line; next }
      rest = substr(line, p + 1)
      q = index(rest, "\"")
      val = substr(rest, 1, q - 1)
      cur = substr(val, 12)
      if (cur == hook) {
        # ganzen Eintrag "LD_PRELOAD=hook" samt folgendem ", " entfernen
        tail = substr(rest, q + 1)
        if (substr(tail, 1, 2) == ", ") tail = substr(tail, 3)
        else if (substr(tail, 1, 1) == ",") tail = substr(tail, 2)
        head = substr(line, 1, p - 1)
        if (substr(tail, 1, 1) == "]") {
          if (substr(head, length(head) - 1) == ", ") head = substr(head, 1, length(head) - 2)
          else if (substr(head, length(head)) == ",") head = substr(head, 1, length(head) - 1)
        }
        line = head tail
      } else {
        k = index(cur, ":" hook)
        if (k > 0) cur = substr(cur, 1, k - 1) substr(cur, k + 1 + length(hook))
        else {
          k = index(cur, hook ":")
          if (k > 0) cur = substr(cur, 1, k - 1) substr(cur, k + length(hook) + 1)
          else { rc = 5; print $0; next }
        }
        line = substr(line, 1, p) "LD_PRELOAD=" cur substr(rest, q)
      }
      print line; next
    }
  }
  print line
}
END { if (!done) exit 3; exit rc }
