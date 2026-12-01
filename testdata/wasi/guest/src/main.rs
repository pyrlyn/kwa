//! The output depends only on the arguments, the environment, standard input and the files in the
//! preopened directory, so that two engines can be compared byte for byte.
//!
//! usage: guest <directory> [--exit CODE] [word...]

use std::env;
use std::fs;
use std::io::{self, Read, Write};
use std::path::Path;
use std::process;
use std::time::{Instant, SystemTime, UNIX_EPOCH};

fn main() {
    let args: Vec<String> = env::args().collect();
    let dir = args.get(1).cloned().unwrap_or_else(|| ".".to_string());
    let mut exit = 0;
    let mut words = Vec::new();
    let mut rest = args.iter().skip(2);
    while let Some(arg) = rest.next() {
        if arg == "--exit" {
            exit = rest.next().and_then(|code| code.parse().ok()).unwrap_or(1);
        } else {
            words.push(arg.clone());
        }
    }
    println!("args: {:?}", words);
    match env::var("GREETING") {
        Ok(value) => println!("GREETING={}", value),
        Err(_) => println!("GREETING is not set"),
    }
    let mut names: Vec<String> = env::vars().map(|(key, _)| key).collect();
    names.sort();
    println!("environment: {:?}", names);

    let mut input = String::new();
    io::stdin().read_to_string(&mut input).expect("read stdin");
    println!("stdin: {:?}", input.to_uppercase());

    let wall = SystemTime::now().duration_since(UNIX_EPOCH).expect("time after 1970");
    println!("realtime after 2020: {}", wall.as_secs() > 1_577_836_800);
    let start = Instant::now();
    let mut buffer = [0u8; 64];
    getrandom(&mut buffer);
    println!("random bytes vary: {}", buffer.iter().any(|&b| b != buffer[0]));
    println!("monotonic: {}", Instant::now() >= start);

    files(Path::new(&dir));

    eprintln!("done, exit {}", exit);
    io::stdout().flush().unwrap();
    process::exit(exit);
}

/// std has no public API for random bytes, so this calls random_get directly.
fn getrandom(buffer: &mut [u8]) {
    let status = unsafe { wasi_random_get(buffer.as_mut_ptr(), buffer.len()) };
    assert_eq!(status, 0, "random_get");
}

#[link(wasm_import_module = "wasi_snapshot_preview1")]
extern "C" {
    #[link_name = "random_get"]
    fn wasi_random_get(buf: *mut u8, len: usize) -> u16;
}

fn files(dir: &Path) {
    let input = dir.join("input.txt");
    match fs::read_to_string(&input) {
        Ok(text) => println!("input.txt: {} lines, {} words", text.lines().count(), text.split_whitespace().count()),
        Err(error) => println!("input.txt: {}", error.kind()),
    }
    let out = dir.join("out");
    fs::create_dir_all(&out).expect("mkdir out");
    let report = out.join("report.txt");
    fs::write(&report, "report\n").expect("write report");
    let mut file = fs::OpenOptions::new().append(true).open(&report).expect("open for append");
    file.write_all(b"appended\n").expect("append");
    drop(file);
    println!("report: {:?}", fs::read_to_string(&report).expect("read report"));
    println!("report size: {}", fs::metadata(&report).expect("stat").len());
    fs::rename(&report, out.join("renamed.txt")).expect("rename");
    let mut entries: Vec<String> = fs::read_dir(&out)
        .expect("read_dir")
        .map(|entry| entry.expect("entry").file_name().to_string_lossy().into_owned())
        .collect();
    entries.sort();
    println!("out: {:?}", entries);
    fs::remove_file(out.join("renamed.txt")).expect("remove file");
    fs::remove_dir(&out).expect("remove dir");
    match fs::read_to_string(dir.join("../outside.txt")) {
        Ok(_) => println!("escaped the sandbox!"),
        Err(error) => println!("outside: {}", error.kind()),
    }
    match fs::read_to_string("/etc/passwd") {
        Ok(_) => println!("read /etc/passwd!"),
        Err(error) => println!("/etc/passwd: {}", error.kind()),
    }
}
