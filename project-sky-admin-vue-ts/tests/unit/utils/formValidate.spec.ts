import { pastWeek } from '@/utils/formValidate'
const ActualDate = Date
afterEach(() => {
  global.Date = ActualDate
})
it.each(['2026-10-12', '2026-10-17', '2026-10-18', '2027-01-03'])(
  'returns current Monday through Sunday for %s',
  day => {
    const fixed = new ActualDate(day + 'T12:00:00')
    global.Date = class extends ActualDate {
      constructor(value?: any) {
        super(value === undefined ? fixed.getTime() : value)
      }
    } as any
    expect(pastWeek()).toEqual(
      day === '2027-01-03' ? ['2026-12-28', '2027-01-03'] : ['2026-10-12', '2026-10-18']
    )
  }
)
