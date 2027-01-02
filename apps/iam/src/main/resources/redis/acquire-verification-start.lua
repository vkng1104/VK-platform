-- Counts one start against several sliding-window limits, or against none of them.
-- Redis runs a script alone, so two starts cannot both take the last place.
--
-- KEYS[i]              sorted set that limit i counts. Several limits may share one.
-- ARGV[1]              ID of this start
-- ARGV[2i], ARGV[2i+1] limit i: how many starts, in how many milliseconds
--
-- Returns {milliseconds to wait or 0, the limit that asks for that wait or 0, starts in the last set}
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)

local wait = 0
local refused_by = 0
local longest_window = {}
for i, key in ipairs(KEYS) do
  local limit = tonumber(ARGV[2 * i])
  local window = tonumber(ARGV[2 * i + 1])
  longest_window[key] = math.max(longest_window[key] or 0, window)

  -- The window is full until the oldest of its newest `limit` starts has left it.
  local oldest = redis.call('ZRANGE', key, -limit, -limit, 'WITHSCORES')
  if oldest[2] and oldest[2] + window - now > wait then
    wait = oldest[2] + window - now
    refused_by = i
  end
end

if wait == 0 then
  for key, window in pairs(longest_window) do
    redis.call('ZREMRANGEBYSCORE', key, '-inf', now - window)
    redis.call('ZADD', key, now, ARGV[1])
    redis.call('PEXPIRE', key, window)
  end
end

return {wait, refused_by, redis.call('ZCARD', KEYS[#KEYS])}
