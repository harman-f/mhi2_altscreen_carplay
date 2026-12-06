# Source-first pairing syntax component (compile-only)

The two files in evo/ are unmodified original project code from mlb-evo/mhi2q-evo at ea4c077d7308b20468a8424433ceb27f837f5fac, src/carplay_manager/airplay/pairing/. Copyright (c) 2024-2026 LuKa (@LuKa_dev) and contributors. License GPL-3.0-only, with upstream additional permissions reproduced in evo/LICENSE-EXCEPTIONS.md. The repository root LICENSE is the GPLv3 text. No other upstream source, SDK or firmware is included. The separate archive and its wrapper/test are GPL-3.0-only; the existing original control library retains its own GPL-3.0-or-later license. Any eventual combined work must meet GPLv3 and applicable third-party terms; no OEM linking permission is inferred for our new code.

The existing control module remains independent. This candidate uses the upstream whole-message field map for pairing, not the existing generic per-field TLV extraction. The wrapper rejects malformed framing, duplicate nonfragmented fields, aliasing, invalid state syntax and partial results. It does NOT implement Pair Setup/Verify, authenticate any phone or alter an OEM process. Field requirements, cryptographic verification, secure storage, and the stock receiver/SI adapter remain separate gates. Treat the upstream low-level functions as internal and use the validated wrapper for incoming pairing messages.

Host: bash modules/wireless/build/build_pairing.sh /absolute/output host
QNX compile-only (requires pinned toolchain): bash modules/wireless/build/build_pairing.sh /absolute/output qnx

No runtime registration, package installation, automatic enablement or receiver capability claim. The former control fixtures are preserved from the public source prototype, with the separate pairing build appended to their build recipe. Menu and installer integration remain pending; the module is deliberately outside release packaging until a real adapter is qualified.
