// Drives a Paper server (../../server) through its console and joins it with a bot.
import { spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import mineflayer from 'mineflayer'

const version = process.env.MINECRAFT
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))

const server = spawn('java', ['-Xmx1500M', '-jar', 'paper.jar', '--nogui'], { cwd: 'server' })
const log = []
createInterface({ input: server.stdout }).on('line', line => { log.push(line); console.log(line) })
server.stderr.pipe(process.stderr)
const run = command => server.stdin.write(command + '\n')

async function until (what, check, ms = 10000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(50)) {
    const value = check()
    if (value) return value
  }
  throw new Error('Timed out waiting for: ' + what)
}

function check (condition, what) {
  if (!condition) throw new Error('FAILED: ' + what)
  console.log('ok - ' + what)
}

let failed = false
try {
  await until('server start', () => log.some(l => l.includes('Done (')), 240000)
  check(log.some(l => l.includes('RexChat has been enabled successfully')), 'plugin enables')

  const bot = mineflayer.createBot({ host: '127.0.0.1', username: 'Tester', version, auth: 'offline' })
  bot.on('error', e => console.error('bot error', e))
  bot.on('kicked', reason => console.error('bot kicked', JSON.stringify(reason)))
  const messages = []
  bot.on('message', m => messages.push({ text: m.toString(), raw: JSON.stringify(m.json) }))
  await new Promise((resolve, reject) => {
    bot.once('spawn', resolve)
    setTimeout(() => reject(new Error('bot did not spawn')), 60000).unref()
  })

  // Items as block NBT changed in 1.20.5, so fill the chests with /item instead.
  run('forceload add 0 0')
  run('setblock 0 100 0 minecraft:stone')
  run('setblock 0 101 3 minecraft:chest[facing=north]')
  run('item replace block 0 101 3 container.4 with minecraft:diamond 5')
  run('setblock 10 100 0 minecraft:stone')
  run('setblock 10 101 3 minecraft:chest[facing=north,type=left]')
  run('setblock 11 101 3 minecraft:chest[facing=north,type=right]')
  run('item replace block 10 101 3 container.0 with minecraft:emerald 7')
  run('item replace block 11 101 3 container.0 with minecraft:emerald 7')
  run('experience set Tester 30 levels')

  // Yaw 0 faces +z, pitch 35 looks down at the chest.
  const stand = async x => { run(`tp Tester ${x}.5 101 0.5 0 25`); await sleep(1500) }
  const say = async text => {
    const from = messages.length
    bot.chat(text)
    await until('reply to ' + text, () => messages.slice(from).some(m => m.text.includes('Tester:')))
    await sleep(500)
    return messages.slice(from)
  }
  const line = list => list.find(m => m.text.includes('Tester:'))
  const chestId = list => /rexchat viewchest ([0-9a-f]+)/.exec(line(list).raw)?.[1]
  const open = async pos => {
    const window = await bot.openContainer(bot.blockAt(bot.entity.position.offset(...pos).floored()))
    bot.closeWindow(window)
    await sleep(500)
  }
  const preview = async id => {
    const opened = new Promise(resolve => bot.once('windowOpen', resolve))
    bot.chat('/rexchat viewchest ' + id)
    const window = await Promise.race([opened, sleep(10000).then(() => { throw new Error('preview did not open') })])
    await sleep(500)
    const items = window.slots.slice(0, window.inventoryStart).filter(Boolean)
    const result = { size: window.inventoryStart, items: items.map(i => `${i.name}x${i.count}`) }
    bot.closeWindow(window)
    await sleep(500)
    return result
  }

  await stand(0)
  let got = await say('look [chest]')
  check(!chestId(got), 'a chest the player never opened is not shared')
  check(got.some(m => m.text.includes('Open that container once')), 'player is told to open it first')

  await open([0, 0, 3])
  got = await say('look [CHEST] nice')
  check(chestId(got), 'an opened chest is shared')
  let view = await preview(chestId(got))
  check(view.size === 27 && view.items.join() === 'diamondx5', 'preview shows the chest: ' + JSON.stringify(view))

  await stand(10)
  await open([0, 0, 3])
  got = await say('[chest]')
  check(chestId(got), 'a double chest is shared')
  view = await preview(chestId(got))
  check(view.size === 54 && view.items.join() === 'emeraldx7,emeraldx7', 'preview shows both halves: ' + JSON.stringify(view))

  run('tp Tester 10.5 101 0.5 180 -60')
  await sleep(1500)
  got = await say('[chest]')
  check(line(got).text.includes('Look at a chest'), 'looking at nothing shows the hint')

  got = await say('i am [xp] and [level]')
  check((line(got).text.match(/Level 30/g) || []).length === 2, '[xp] and [level] show the level: ' + line(got).text)
  check(line(got).raw.includes('1395'), 'hover shows total XP')

  check(!log.some(l => /RexChat.*(Exception|Error)|Could not pass event.*RexChat/.test(l)), 'no RexChat errors in the log')
} catch (error) {
  failed = true
  console.error(error)
} finally {
  run('stop')
  await Promise.race([new Promise(resolve => server.once('exit', resolve)), sleep(30000)])
  server.kill('SIGKILL')
  process.exit(failed ? 1 : 0)
}
