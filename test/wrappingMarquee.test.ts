import { reactive } from 'vue'
import { afterEach, describe, expect, it, vi } from 'vitest'
import WrappingMarquee from '../assets/WrappingMarquee.js'

// Every player open logged "TypeError: Cannot read private member #e ... at Proxy.startTimer":
// the instance lived in a Vue ref, and #private fields cannot be read through Vue's Proxy.
describe('WrappingMarquee behind a reactive proxy', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('can start and reset its timer', () => {
    vi.useFakeTimers()
    const marquee = reactive(new WrappingMarquee(null as unknown as HTMLElement))
    expect(() => {
      marquee.startTimer()
    }).not.toThrow()
    vi.stubGlobal('window', { cancelAnimationFrame: () => undefined })
    expect(() => {
      marquee.reset()
    }).not.toThrow()
    vi.unstubAllGlobals()
  })
})
