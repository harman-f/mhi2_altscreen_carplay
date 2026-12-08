# compare.awk ALT NEU - prueft: gleiche Zeilenzahl, genau eine geaenderte Zeile,
# gleiche Anzahl { } [ ] in beiden Dateien. Gibt alte/neue Zeile aus. Exit 0 ok, 1 Fehler.
function cnt(s, c,   n, i) { n = 0; for (i = 1; i <= length(s); i++) if (substr(s, i, 1) == c) n++; return n }
NR == FNR { a[FNR] = $0; na = FNR; ob += cnt($0, "{"); cb += cnt($0, "}"); os += cnt($0, "["); cs += cnt($0, "]"); next }
{ nb = FNR; ob2 += cnt($0, "{"); cb2 += cnt($0, "}"); os2 += cnt($0, "["); cs2 += cnt($0, "]")
  if (a[FNR] != $0) { d++; dl = FNR; print "ALT[" FNR "]: " a[FNR]; print "NEU[" FNR "]: " $0 } }
END {
  ok = 1
  if (na != nb) { print "FEHLER Zeilenzahl " na " != " nb; ok = 0 }
  if (d != 1) { print "FEHLER geaenderte Zeilen: " d; ok = 0 }
  if (ob != ob2 || cb != cb2 || os != os2 || cs != cs2) { print "FEHLER Klammerbilanz"; ok = 0 }
  if (ob != cb || os != cs) { print "FEHLER Klammern unausgeglichen"; ok = 0 }
  if (ok) { print "COMPARE_OK zeile=" dl; exit 0 }
  exit 1
}
