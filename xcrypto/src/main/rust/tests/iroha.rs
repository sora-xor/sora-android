use nexus_signing::*;

const SEED: [u8; 32] = [7; 32];

fn unhex(text: &serde_json::Value) -> Vec<u8> {
    hex::decode(text.as_str().unwrap()).unwrap()
}

/// `reference.json` was printed by Iroha's own `KeyPair::try_from_seed` and `Signature::try_new`
/// (release c1fa3a7f, the one Taira runs).
#[test]
fn keys_and_signatures_are_those_of_iroha() {
    let rows: Vec<serde_json::Value> = serde_json::from_str(include_str!("../reference.json")).unwrap();
    let mut seen = std::collections::BTreeSet::new();
    for row in rows.iter().filter(|row| row["tag"].as_u64().unwrap() > 1) {
        let (tag, name) = (row["tag"].as_u64().unwrap() as u8, &row["name"]);
        let (seed, message) = (unhex(&row["seed"]), unhex(&row["message"]));
        let key = public_key(tag, &seed).unwrap();
        assert_eq!(hex::encode(&key), row["publicKey"].as_str().unwrap(), "{name}: key");
        verify(tag, &key, &message, &unhex(&row["signature"])).unwrap_or_else(|e| panic!("{name}: Iroha's signature: {e:?}"));
        let own = sign(tag, &seed, &message).unwrap();
        assert_eq!(own.len(), unhex(&row["signature"]).len(), "{name}: size");
        // Iroha puts fresh randomness into ML-DSA and GOST signatures: no two are the same bytes.
        // All others are the same bytes as Iroha's.
        if matches!(tag, 4..=9 | 11) {
            assert_ne!(own, sign(tag, &seed, &message).unwrap(), "{name}: no randomness");
        } else {
            assert_eq!(hex::encode(own), row["signature"].as_str().unwrap(), "{name}: signature");
        }
        seen.insert(tag);
    }
    assert_eq!(seen.into_iter().collect::<Vec<_>>(), Algorithm::ALL.map(|a| a as u8));
}

#[test]
fn every_algorithm_signs_and_refuses_changes() {
    for a in Algorithm::ALL {
        let tag = a as u8;
        let key = public_key(tag, &SEED).unwrap();
        assert_ne!(key, public_key(tag, &[8; 32]).unwrap(), "{a:?}");
        let mut signature = sign(tag, &SEED, b"message").unwrap();
        verify(tag, &key, b"message", &signature).unwrap();
        assert!(verify(tag, &key, b"massage", &signature).is_err(), "{a:?}: other message");
        assert!(verify(tag, &public_key(tag, &[8; 32]).unwrap(), b"message", &signature).is_err(), "{a:?}: other key");
        check_key(tag, &key).unwrap();
        for wrong in [vec![0; key.len()], vec![0xff; key.len()], key[1..].to_vec(), [&key[..], &[0]].concat()] {
            // Every string of the right length but all zeros encodes an ML-DSA or Aigis key.
            if wrong.len() != key.len() || wrong[0] == 0 || !matches!(tag, 4 | 11 | 12) {
                assert_eq!(check_key(tag, &wrong), Err(Failure::Key), "{a:?}: wrong key");
            }
        }
        for other in Algorithm::ALL.into_iter().filter(|o| *o != a) {
            assert!(verify(other as u8, &key, b"message", &signature).is_err(), "{a:?} read as {other:?}");
        }
        let last = signature.len() - 1;
        for at in [0, last / 2, last] {
            signature[at] ^= 1;
            assert!(verify(tag, &key, b"message", &signature).is_err(), "{a:?}: changed signature at {at}");
            signature[at] ^= 1;
        }
        assert!(verify(tag, &key, b"message", &vec![0; signature.len()]).is_err(), "{a:?}: empty signature");
        assert!(verify(tag, &vec![0; key.len()], b"message", &signature).is_err(), "{a:?}: empty key");
        assert!(verify(tag, &key[1..], b"message", &signature).is_err(), "{a:?}: short key");
        signature.push(0);
        assert!(verify(tag, &key, b"message", &signature).is_err(), "{a:?}: long signature");
        signature.truncate(last);
        assert!(verify(tag, &key, b"message", &signature).is_err(), "{a:?}: short signature");
        assert!(key.len() <= MAX_OUTPUT_BYTES && last < MAX_OUTPUT_BYTES);
        sign(tag, &SEED, b"").unwrap();
    }
}

#[test]
fn bad_input_is_refused() {
    for tag in [0, 1, 13, 255] {
        assert_eq!(public_key(tag, &SEED), Err(Failure::Algorithm));
        assert_eq!(sign(tag, &SEED, b""), Err(Failure::Algorithm));
        assert_eq!(check_key(tag, &[]), Err(Failure::Algorithm));
        assert_eq!(verify(tag, &[], b"", &[]), Err(Failure::Algorithm));
    }
    for a in Algorithm::ALL {
        assert_eq!(public_key(a as u8, &[0; 32]), Err(Failure::Input));
        assert_eq!(public_key(a as u8, &[7; 31]), Err(Failure::Input));
        assert_eq!(sign(a as u8, &[7; 33], b"m"), Err(Failure::Input));
        assert!(verify(a as u8, &[], b"m", &[]).is_err());
    }
}

#[test]
fn the_c_interface_checks_pointers_and_space() {
    let (mut out, mut n) = ([0u8; 96], 9usize);
    unsafe {
        assert_eq!(c::nexus_signing_public_key(2, SEED.as_ptr(), 32, out.as_mut_ptr(), 96, &mut n), 0);
        assert_eq!((n, &out[..48]), (48, public_key(2, &SEED).unwrap().as_slice()));
        assert_eq!(c::nexus_signing_public_key(2, SEED.as_ptr(), 32, out.as_mut_ptr(), 47, &mut n), -5);
        assert_eq!(n, 0);
        assert_eq!(c::nexus_signing_public_key(2, std::ptr::null(), 32, out.as_mut_ptr(), 96, &mut n), -2);
        assert_eq!(c::nexus_signing_public_key(2, SEED.as_ptr(), 32, std::ptr::null_mut(), 96, &mut n), -2);
        let key = out;
        assert_eq!(c::nexus_signing_sign(2, SEED.as_ptr(), 32, b"m".as_ptr(), 1, out.as_mut_ptr(), 96, &mut n), 0);
        assert_eq!(n, 96);
        assert_eq!(c::nexus_signing_verify(2, key.as_ptr(), 48, b"m".as_ptr(), 1, out.as_ptr(), 96), 0);
        assert_eq!(c::nexus_signing_verify(2, key.as_ptr(), 48, b"n".as_ptr(), 1, out.as_ptr(), 96), -4);
        assert_eq!(c::nexus_signing_verify(2, std::ptr::null(), 48, b"m".as_ptr(), 1, out.as_ptr(), 96), -2);
    }
}

/// A background thread of iOS has 512 KiB of stack and may have used most of it.
#[test]
fn every_algorithm_works_on_a_small_thread() {
    let small = std::thread::Builder::new().stack_size(64 << 10).spawn(|| {
        for algorithm in Algorithm::ALL {
            let tag = algorithm as u8;
            let key = public_key(tag, &[7; 32]).unwrap();
            let signature = sign(tag, &[7; 32], b"small").unwrap();
            assert_eq!(check_key(tag, &key), Ok(()));
            assert_eq!(verify(tag, &key, b"small", &signature), Ok(()));
        }
    });
    small.unwrap().join().unwrap();
}
