// Minimal Minecraft RCON client for the dev-server smoke test.
// Usage: node tools/rcon.js <host> <port> <password> <command...>
const net = require('net');

const [host, port, password, ...cmdParts] = process.argv.slice(2);
const command = cmdParts.join(' ');

function packet(id, type, payload) {
  const body = Buffer.concat([
    Buffer.from([id & 0xff, (id >> 8) & 0xff, (id >> 16) & 0xff, (id >> 24) & 0xff]),
    Buffer.from([type & 0xff, (type >> 8) & 0xff, (type >> 16) & 0xff, (type >> 24) & 0xff]),
    Buffer.from(payload, 'ascii'),
    Buffer.from([0, 0]),
  ]);
  const len = Buffer.alloc(4);
  len.writeInt32LE(body.length, 0);
  return Buffer.concat([len, body]);
}

const socket = net.createConnection({ host, port }, () => {
  socket.write(packet(1, 3, password));
});

let buffer = Buffer.alloc(0);
let authed = false;

socket.on('data', (chunk) => {
  buffer = Buffer.concat([buffer, chunk]);
  while (buffer.length >= 4) {
    const len = buffer.readInt32LE(0);
    if (buffer.length < 4 + len) break;
    const body = buffer.subarray(4, 4 + len);
    buffer = buffer.subarray(4 + len);
    const id = body.readInt32LE(0);
    const type = body.readInt32LE(4);
    const payload = body.subarray(8, body.length - 2).toString('ascii');
    if (!authed) {
      authed = true;
      if (id === -1) {
        console.error('RCON auth failed');
        process.exit(2);
      }
      socket.write(packet(2, 2, command));
      setTimeout(() => socket.end(), 1500);
    } else {
      if (payload) console.log(payload);
    }
  }
});

socket.on('error', (err) => {
  console.error('RCON error:', err.message);
  process.exit(1);
});
