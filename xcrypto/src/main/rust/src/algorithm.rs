//! Iroha's algorithm registry and the error names that its files use.

use std::fmt;

/// The numbers are Iroha's algorithm tags. They are part of the interface.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum Algorithm {
    BlsNormal = 2,
    BlsSmall = 3,
    MlDsa = 4,
    Gost3410_2012_256ParamSetA = 5,
    Gost3410_2012_256ParamSetB = 6,
    Gost3410_2012_256ParamSetC = 7,
    Gost3410_2012_512ParamSetA = 8,
    Gost3410_2012_512ParamSetB = 9,
    Sm2 = 10,
    MlDsa87 = 11,
    AigisSig2Sm3 = 12,
}

impl Algorithm {
    /// Ed25519 (0) and secp256k1 (1) are not here: the wallets sign those themselves.
    pub const ALL: [Self; 11] = [
        Self::BlsNormal,
        Self::BlsSmall,
        Self::MlDsa,
        Self::Gost3410_2012_256ParamSetA,
        Self::Gost3410_2012_256ParamSetB,
        Self::Gost3410_2012_256ParamSetC,
        Self::Gost3410_2012_512ParamSetA,
        Self::Gost3410_2012_512ParamSetB,
        Self::Sm2,
        Self::MlDsa87,
        Self::AigisSig2Sm3,
    ];
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ParseError {
    Invalid(String),
}

impl fmt::Display for ParseError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let Self::Invalid(reason) = self;
        f.write_str(reason)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Error {
    Parse(ParseError),
    KeyGen(String),
    Signing(String),
    BadSignature,
}

impl From<ParseError> for Error {
    fn from(error: ParseError) -> Self {
        Self::Parse(error)
    }
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Parse(error) => error.fmt(f),
            Self::KeyGen(reason) | Self::Signing(reason) => f.write_str(reason),
            Self::BadSignature => f.write_str("bad signature"),
        }
    }
}
